package com.cowork.preference.domain.teamrole.repository.impl

import com.cowork.preference.domain.access.permission.PermissionKeys
import com.cowork.preference.domain.teamrole.model.TeamAccessPermissions
import com.cowork.preference.domain.teamrole.repository.TeamAccessStateRepository
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.messaging.event.PreferenceTopics
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.SqlJson
import java.time.OffsetDateTime

@Repository
internal class TeamAccessStateRepositoryImpl(
    private val databaseClient: DatabaseClient,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : TeamAccessStateRepository {
    private val states = databaseClient.table(
        "tb_team_access_states",
        primaryKey = listOf(TeamState::teamId, TeamState::accountId),
    ) {
        json(TeamState::permissions, JsonObject::toString, ::readJsonObject)
    }

    override suspend fun refresh(teamId: Long, accountId: Long?) {
        // The caller's ordered outbox transaction serializes recomputation, so an older decision cannot be published last.
        val inputs = TeamAccessInputs.load(databaseClient, teamId, accountId)
        val existing = states.find {
            where(TeamState::teamId, teamId)
            if (accountId != null) where(TeamState::accountId, accountId)
        }.toList().associateBy { it.accountId }
        (inputs.memberIds + existing.keys).sorted().forEach { memberId ->
            val membershipVersion = inputs.membershipVersion(memberId)
            val authorizationVersion = inputs.authorizationVersion(memberId)
            val active = inputs.isActive(memberId) && authorizationVersion != null
            val roles = inputs.roles(memberId)
            // 기본 권한만 바뀌어도 판정 버전을 갱신한다.
            val permissions = buildJsonObject {
                TeamAccessPermissions.resolve(roles, active).forEach { (key, allowed) -> put(key, allowed) }
                TeamAccessPermissions.baseGrants(roles, active).forEach { put(it, true) }
            }
            val previous = existing[memberId]
            if (previous != null && previous.permissions == permissions &&
                previous.sourceMembershipVersion.toInstant() ==
                membershipVersion.toInstant() &&
                previous.sourceAuthorizationVersion?.toInstant() ==
                authorizationVersion?.toInstant()
            ) {
                return@forEach
            }
            val state = databaseClient.sql(
                """
                INSERT INTO tb_team_access_states
                    (team_id, account_id, permissions, source_membership_version, source_authorization_version,
                     state_occurred_at)
                VALUES ($1, $2, $3::jsonb, $4, $5, clock_timestamp())
                ON CONFLICT (team_id, account_id) DO UPDATE SET
                    permissions = EXCLUDED.permissions,
                    source_membership_version = EXCLUDED.source_membership_version,
                    source_authorization_version = EXCLUDED.source_authorization_version,
                    state_occurred_at = GREATEST(clock_timestamp(), tb_team_access_states.state_occurred_at + INTERVAL '1 microsecond')
                RETURNING *
                """.trimIndent(),
            )
                .bind(0, teamId)
                .bind(1, memberId)
                .bind(2, SqlJson(permissions.toString()))
                .bind(3, membershipVersion)
                .bindNullable(4, authorizationVersion)
                .map(states.rowMapper).one()
            preferenceOutboxRepository.enqueue(event(state))
        }
    }

    override suspend fun publishSnapshot() {
        val teams = databaseClient.sql(
            "SELECT DISTINCT team_id FROM tb_team_member_projections " +
                "UNION SELECT team_id FROM tb_team_access_states ORDER BY team_id",
        )
            .mapTo<Long>().list()
        teams.forEach { refresh(it) }
        states.find {
            orderBy(TeamState::teamId)
            orderBy(TeamState::accountId)
        }.toList().forEach { preferenceOutboxRepository.enqueue(event(it)) }
    }

    private data class TeamState(
        val teamId: Long,
        val permissions: JsonObject,
        val accountId: Long,
        val sourceMembershipVersion: OffsetDateTime,
        val sourceAuthorizationVersion: OffsetDateTime?,
        val stateOccurredAt: OffsetDateTime,
    )

    private fun event(row: TeamState): PreferenceEvent {
        val teamId = row.teamId
        val accountId = row.accountId
        val version = row.stateOccurredAt.toInstant()
        val permissions = row.permissions
        val (teamKeys, baseGrants) = permissions.keys.partition { it in PermissionKeys.TEAM_SCOPED }
        return PreferenceEvent(
            PreferenceTopics.TEAM_ACCESS_STATE_TOPIC,
            "$teamId:$accountId",
            buildJsonObject {
                put("eventType", "UPSERT")
                put("teamId", teamId)
                put("accountId", accountId)
                putJsonObject("permissions") {
                    teamKeys.forEach { put(it, permissions[it].booleanOrNull()) }
                }
                putJsonArray("baseGrants") {
                    baseGrants.filter { permissions[it].booleanOrNull() == true }.sorted().forEach { add(it) }
                }
                put("sourceMembershipVersion", row.sourceMembershipVersion.toInstant().toString())
                put("sourceAuthorizationVersion", row.sourceAuthorizationVersion?.toInstant()?.toString())
                put("occurredAt", version.toString())
            },
            version,
        )
    }
}
