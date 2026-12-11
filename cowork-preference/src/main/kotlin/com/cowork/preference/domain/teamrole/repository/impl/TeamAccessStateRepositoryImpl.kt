package com.cowork.preference.domain.teamrole.repository.impl

import com.cowork.preference.domain.access.permission.PermissionKeys
import com.cowork.preference.domain.teamrole.model.TeamAccessPermissions
import com.cowork.preference.domain.teamrole.repository.TeamAccessStateRepository
import com.cowork.preference.global.json.jsonMapper
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.messaging.event.PreferenceTopics
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import io.vaxcer.core.Repository
import io.vaxcer.data.DatabaseClient
import io.vaxcer.data.SqlJson
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode
import java.time.OffsetDateTime

@Repository
internal class TeamAccessStateRepositoryImpl(
    private val databaseClient: DatabaseClient,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : TeamAccessStateRepository {
    override suspend fun refresh(teamId: Long, accountId: Long?) {
        // The caller's ordered outbox transaction serializes recomputation, so an older decision cannot be published last.
        val inputs = TeamAccessInputs.load(databaseClient, teamId, accountId)
        val existing = databaseClient.sql(
            "SELECT * FROM tb_team_access_states WHERE team_id = $1 AND ($2::bigint IS NULL OR account_id = $2)",
        )
            .bind(0, teamId)
            .bindNullable(1, accountId)
            .mapTo<TeamState>().list().associateBy { it.accountId }
        (inputs.memberIds + existing.keys).sorted().forEach { memberId ->
            val membershipVersion = inputs.membershipVersion(memberId)
            val authorizationVersion = inputs.authorizationVersion(memberId)
            val active = inputs.isActive(memberId) && authorizationVersion != null
            val roles = inputs.roles(memberId)
            // 기본 권한만 바뀌어도 판정 버전을 갱신한다.
            val permissions = jsonMapper.valueToTree<ObjectNode>(TeamAccessPermissions.resolve(roles, active))
            TeamAccessPermissions.baseGrants(roles, active).forEach { permissions.put(it, true) }
            val previous = existing[memberId]
            if (previous != null && readJsonObject(previous.permissions.text) == permissions &&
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
                .mapTo<TeamState>().one()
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
        val states = databaseClient.sql("SELECT * FROM tb_team_access_states ORDER BY team_id, account_id")
            .mapTo<TeamState>().list()
        states.forEach { preferenceOutboxRepository.enqueue(event(it)) }
    }

    private data class TeamState(
        val teamId: Long,
        val permissions: SqlJson,
        val accountId: Long,
        val sourceMembershipVersion: OffsetDateTime,
        val sourceAuthorizationVersion: OffsetDateTime?,
        val stateOccurredAt: OffsetDateTime,
    )

    private fun event(row: TeamState): PreferenceEvent {
        val teamId = row.teamId
        val accountId = row.accountId
        val version = row.stateOccurredAt.toInstant()
        val permissions = readJsonObject(row.permissions.text)
        val (teamKeys, baseGrants) = permissions.propertyNames().partition { it in PermissionKeys.TEAM_SCOPED }
        return PreferenceEvent(
            PreferenceTopics.TEAM_ACCESS_STATE_TOPIC,
            "$teamId:$accountId",
            jsonMapper.createObjectNode().put("eventType", "UPSERT")
                .put("teamId", teamId).put("accountId", accountId)
                .set(
                    "permissions",
                    jsonMapper.valueToTree<ObjectNode>(
                        teamKeys.associateWith {
                            permissions.get(it)?.booleanValueOpt()?.orElse(null)
                        },
                    ),
                )
                .set(
                    "baseGrants",
                    jsonMapper.valueToTree<ArrayNode>(
                        baseGrants.filter {
                            permissions.get(it)?.booleanValueOpt()?.orElse(null) ==
                                true
                        }.sorted(),
                    ),
                )
                .put(
                    "sourceMembershipVersion",
                    row.sourceMembershipVersion.toInstant().toString(),
                )
                .put(
                    "sourceAuthorizationVersion",
                    row.sourceAuthorizationVersion?.toInstant()?.toString(),
                )
                .put("occurredAt", version.toString()),
            version,
        )
    }
}
