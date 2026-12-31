package com.cowork.preference.domain.channelrole.repository.impl

import com.cowork.preference.domain.access.projection.channel.entity.ChannelLifecycleProjection
import com.cowork.preference.domain.channelrole.model.ChannelAccessPermissions
import com.cowork.preference.domain.channelrole.model.ChannelRolePolicyState
import com.cowork.preference.domain.channelrole.repository.ChannelAccessStateRepository
import com.cowork.preference.domain.teamrole.repository.impl.TeamAccessInputs
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.messaging.event.PreferenceTopics
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vaxcer.core.Repository
import org.vaxcer.data.Comparison
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.SqlJson
import java.time.Instant

@Repository
internal class ChannelAccessStateRepositoryImpl(
    private val databaseClient: DatabaseClient,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : ChannelAccessStateRepository {
    private val channelProjections = databaseClient.table(
        "tb_channel_lifecycle_projections",
        ChannelLifecycleProjection::channelId,
    )

    private val policies = databaseClient.channelRolePolicies()

    private val states = databaseClient.table(
        "tb_channel_access_states",
        primaryKey = listOf(ChannelState::channelId, ChannelState::accountId),
    ) {
        json(ChannelState::permissions, JsonObject::toString, ::readJsonObject)
    }

    override suspend fun refreshChannel(channelId: Long) {
        val teamId = channelProjections.find {
            where(ChannelLifecycleProjection::channelId, channelId)
            where(ChannelLifecycleProjection::teamId, Comparison.NE, null)
        }.singleOrNull()?.teamId ?: return
        refresh(teamId, channelId, null)
    }

    override suspend fun refreshTeam(teamId: Long, accountId: Long?) = refresh(teamId, null, accountId)

    private suspend fun refresh(teamId: Long, channelId: Long?, accountId: Long?) {
        // The caller's ordered outbox transaction serializes recomputation, so an older decision cannot be published last.
        val channels = channelProjections.find {
            where(ChannelLifecycleProjection::teamId, teamId)
            if (channelId != null) where(ChannelLifecycleProjection::channelId, channelId)
            orderBy(ChannelLifecycleProjection::channelId)
        }.toList()
        if (channels.isEmpty()) return
        val inputs = TeamAccessInputs.load(databaseClient, teamId, accountId)
        val overwrites = policies.find {
            where(ChannelRolePolicyState::teamId, teamId)
            if (channelId != null) where(ChannelRolePolicyState::channelId, channelId)
        }.toList().groupBy { it.channelId }
            .mapValues { (_, rows) -> rows.associate { it.roleId to it.overwrites() } }
        val existing = states.find {
            where(ChannelState::teamId, teamId)
            if (channelId != null) where(ChannelState::channelId, channelId)
            if (accountId != null) where(ChannelState::accountId, accountId)
        }.toList().groupBy { it.channelId }
            .mapValues { (_, rows) -> rows.associateBy { it.accountId } }
        channels.forEach { channel ->
            val id = channel.channelId
            val previousStates = existing[id].orEmpty()
            val deleted = channel.deleted
            // A deleted channel only needs deny records for pairs that were already published.
            val memberIds = if (deleted) previousStates.keys else inputs.memberIds + previousStates.keys
            memberIds.sorted().forEach { memberId ->
                val result = ChannelAccessPermissions.resolve(
                    inputs.roles(memberId),
                    overwrites[id].orEmpty(),
                    active = inputs.isActive(memberId),
                    deleted = deleted,
                    isPrivate = channel.isPrivate,
                    channelType = channel.channelType,
                )
                upsert(teamId, id, memberId, result, inputs, previousStates[memberId])
            }
        }
    }

    private suspend fun upsert(
        teamId: Long,
        channelId: Long,
        accountId: Long,
        result: ChannelAccessPermissions.Result,
        inputs: TeamAccessInputs,
        previous: ChannelState?,
    ) {
        val permissions = JsonObject(result.permissions.mapValues { JsonPrimitive(it.value) })
        val membershipVersion = inputs.membershipVersion(accountId)
        val authorizationVersion = inputs.authorizationVersion(accountId)
        if (previous != null && previous.permissions == permissions &&
            previous.canReadPrivate == result.readPrivate &&
            previous.sourceMembershipVersion == membershipVersion.toInstant() &&
            previous.sourceAuthorizationVersion == authorizationVersion?.toInstant()
        ) {
            return
        }
        val state = databaseClient.sql(
            """
            INSERT INTO tb_channel_access_states
                (channel_id, account_id, team_id, permissions, can_read_private, source_membership_version,
                 source_authorization_version, state_occurred_at)
            VALUES ($1, $2, $3, $4::jsonb, $5, $6, $7, clock_timestamp())
            ON CONFLICT (channel_id, account_id) DO UPDATE SET
                permissions = EXCLUDED.permissions,
                can_read_private = EXCLUDED.can_read_private,
                source_membership_version = EXCLUDED.source_membership_version,
                source_authorization_version = EXCLUDED.source_authorization_version,
                state_occurred_at = GREATEST(clock_timestamp(), tb_channel_access_states.state_occurred_at + INTERVAL '1 microsecond')
            RETURNING *
            """.trimIndent(),
        )
            .bind(0, channelId)
            .bind(1, accountId)
            .bind(2, teamId)
            .bind(3, SqlJson(permissions.toString()))
            .bind(4, result.readPrivate)
            .bind(5, membershipVersion)
            .bindNullable(6, authorizationVersion)
            .map(states.rowMapper).one()
        preferenceOutboxRepository.enqueue(event(state))
    }

    override suspend fun publishSnapshot() {
        val teams = databaseClient.sql(
            "SELECT DISTINCT team_id FROM tb_channel_lifecycle_projections WHERE team_id IS NOT NULL " +
                "UNION SELECT team_id FROM tb_channel_access_states ORDER BY team_id",
        )
            .mapTo<Long>().list()
        teams.forEach { refreshTeam(it) }
        // Changed pairs above were already published as live records; only the full replay carries the snapshot flag.
        states.find {
            orderBy(ChannelState::channelId)
            orderBy(ChannelState::accountId)
        }.toList().forEach { preferenceOutboxRepository.enqueue(event(it, snapshot = true)) }
    }

    private data class ChannelState(
        val channelId: Long,
        val teamId: Long,
        val canReadPrivate: Boolean,
        val permissions: JsonObject,
        val accountId: Long,
        val sourceMembershipVersion: Instant,
        val sourceAuthorizationVersion: Instant?,
        val stateOccurredAt: Instant,
    )

    private fun event(row: ChannelState, snapshot: Boolean = false): PreferenceEvent {
        val channelId = row.channelId
        val accountId = row.accountId
        val version = row.stateOccurredAt
        return PreferenceEvent(
            PreferenceTopics.CHANNEL_ACCESS_STATE_TOPIC,
            "$channelId:$accountId",
            buildJsonObject {
                put("eventType", "UPSERT")
                put("channelId", channelId)
                put("accountId", accountId)
                put("teamId", row.teamId)
                put("permissions", row.permissions)
                put("readPrivate", row.canReadPrivate)
                put("sourceMembershipVersion", row.sourceMembershipVersion.toString())
                put("sourceAuthorizationVersion", row.sourceAuthorizationVersion?.toString())
                put("occurredAt", version.toString())
                put("snapshot", snapshot)
            },
            version,
        )
    }
}
