package com.cowork.preference.domain.channelrole.repository.impl

import com.cowork.preference.domain.channelrole.model.ChannelAccessPermissions
import com.cowork.preference.domain.channelrole.repository.ChannelAccessStateRepository
import com.cowork.preference.domain.teamrole.repository.impl.TeamAccessInputs
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.messaging.event.PreferenceTopics
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.SqlJson
import java.time.OffsetDateTime

@Repository
internal class ChannelAccessStateRepositoryImpl(
    private val databaseClient: DatabaseClient,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : ChannelAccessStateRepository {
    override suspend fun refreshChannel(channelId: Long) {
        val teamId =
            databaseClient.sql(
                "SELECT team_id FROM tb_channel_lifecycle_projections WHERE channel_id = $1 AND team_id IS NOT NULL",
            )
                .bind(0, channelId)
                .mapTo<Long>().oneOrNull()
                ?: return
        refresh(teamId, channelId, null)
    }

    override suspend fun refreshTeam(teamId: Long, accountId: Long?) = refresh(teamId, null, accountId)

    private suspend fun refresh(teamId: Long, channelId: Long?, accountId: Long?) {
        // The caller's ordered outbox transaction serializes recomputation, so an older decision cannot be published last.
        val channels = databaseClient.sql(
            "SELECT channel_id, deleted, is_private, channel_type FROM tb_channel_lifecycle_projections " +
                "WHERE team_id = $1 AND ($2::bigint IS NULL OR channel_id = $2) ORDER BY channel_id",
        )
            .bind(0, teamId)
            .bindNullable(1, channelId)
            .mapTo<Channel>().list()
        if (channels.isEmpty()) return
        val inputs = TeamAccessInputs.load(databaseClient, teamId, accountId)
        val overwrites = databaseClient.sql(
            "SELECT channel_id, role_id, permissions FROM tb_channel_role_policies " +
                "WHERE team_id = $1 AND ($2::bigint IS NULL OR channel_id = $2)",
        )
            .bind(0, teamId)
            .bindNullable(1, channelId)
            .mapTo<Overwrite>().list().groupBy { it.channelId }
            .mapValues { (_, rows) ->
                rows.associate { overwrite ->
                    overwrite.roleId to readJsonObject(overwrite.permissions.text)
                        .mapNotNull { (key, value) -> value.booleanOrNull()?.let { key to it } }.toMap()
                }
            }
        val existing = databaseClient.sql(
            "SELECT * FROM tb_channel_access_states WHERE team_id = $1 " +
                "AND ($2::bigint IS NULL OR channel_id = $2) AND ($3::bigint IS NULL OR account_id = $3)",
        )
            .bind(0, teamId)
            .bindNullable(1, channelId)
            .bindNullable(2, accountId)
            .mapTo<ChannelState>().list()
            .groupBy { it.channelId }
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
        if (previous != null && readJsonObject(previous.permissions.text) == permissions &&
            previous.canReadPrivate == result.readPrivate &&
            previous.sourceMembershipVersion.toInstant() == membershipVersion.toInstant() &&
            previous.sourceAuthorizationVersion?.toInstant() ==
            authorizationVersion?.toInstant()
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
            .mapTo<ChannelState>().one()
        preferenceOutboxRepository.enqueue(event(state))
    }

    override suspend fun publishSnapshot() {
        val teams = databaseClient.sql(
            "SELECT DISTINCT team_id FROM tb_channel_lifecycle_projections WHERE team_id IS NOT NULL " +
                "UNION SELECT team_id FROM tb_channel_access_states ORDER BY team_id",
        )
            .mapTo<Long>().list()
        teams.forEach { refreshTeam(it) }
        val states = databaseClient.sql("SELECT * FROM tb_channel_access_states ORDER BY channel_id, account_id")
            .mapTo<ChannelState>().list()
        // Changed pairs above were already published as live records; only the full replay carries the snapshot flag.
        states.forEach { preferenceOutboxRepository.enqueue(event(it, snapshot = true)) }
    }

    private data class ChannelState(
        val channelId: Long,
        val teamId: Long,
        val canReadPrivate: Boolean,
        val permissions: SqlJson,
        val accountId: Long,
        val sourceMembershipVersion: OffsetDateTime,
        val sourceAuthorizationVersion: OffsetDateTime?,
        val stateOccurredAt: OffsetDateTime,
    )

    private data class Channel(
        val channelId: Long,
        val deleted: Boolean,
        val isPrivate: Boolean,
        val channelType: String,
    )

    private data class Overwrite(val channelId: Long, val roleId: Long, val permissions: SqlJson)

    private fun event(row: ChannelState, snapshot: Boolean = false): PreferenceEvent {
        val channelId = row.channelId
        val accountId = row.accountId
        val version = row.stateOccurredAt.toInstant()
        return PreferenceEvent(
            PreferenceTopics.CHANNEL_ACCESS_STATE_TOPIC,
            "$channelId:$accountId",
            buildJsonObject {
                put("eventType", "UPSERT")
                put("channelId", channelId)
                put("accountId", accountId)
                put("teamId", row.teamId)
                put("permissions", readJsonObject(row.permissions.text))
                put("readPrivate", row.canReadPrivate)
                put("sourceMembershipVersion", row.sourceMembershipVersion.toInstant().toString())
                put("sourceAuthorizationVersion", row.sourceAuthorizationVersion?.toInstant()?.toString())
                put("occurredAt", version.toString())
                put("snapshot", snapshot)
            },
            version,
        )
    }
}
