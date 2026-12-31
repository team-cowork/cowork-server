package com.cowork.preference.domain.channelrole.repository.impl

import com.cowork.preference.domain.channelrole.model.ChannelRolePermissionResolver
import com.cowork.preference.domain.channelrole.model.ChannelRolePolicyState
import com.cowork.preference.domain.channelrole.repository.ChannelRolePolicyRepository
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.readJsonObject
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.Row
import org.vaxcer.data.SqlJson
import java.time.OffsetDateTime

@Repository
internal class ChannelRolePolicyRepositoryImpl(private val databaseClient: DatabaseClient) :
    ChannelRolePolicyRepository {

    override suspend fun canAccess(
        teamId: Long,
        accountId: Long,
        channelId: Long,
        permission: String,
        isPrivate: Boolean,
    ): Boolean {
        val roles = databaseClient.sql(
            """
            SELECT d.is_default,
                   COALESCE((d.permissions ->> 'administrator')::boolean, FALSE) AS administrator,
                   COALESCE((d.permissions ->> :permission)::boolean, FALSE) AS allowed,
                   (p.permissions ->> :permission)::boolean AS overwrite
            FROM tb_team_role_definitions d
            LEFT JOIN tb_channel_role_policies p
                ON p.team_id = d.team_id AND p.role_id = d.id AND p.channel_id = :channelId
            WHERE d.team_id = :teamId AND (d.is_default OR EXISTS (
                SELECT 1 FROM tb_account_team_roles a
                WHERE a.team_id = d.team_id AND a.role_id = d.id AND a.account_id = :accountId
            ))
            """.trimIndent(),
        ).bind("accountId", accountId).bind("teamId", teamId)
            .bind("channelId", channelId).bind("permission", permission)
            .map { row ->
                ChannelRolePermissionResolver.RolePermission(
                    isDefault = row.get<Boolean>("is_default"),
                    allowed = row.get<Boolean>("allowed"),
                    overwrite = row.getOrNull<Boolean>("overwrite"),
                    administrator = row.get<Boolean>("administrator"),
                )
            }.list()
        return ChannelRolePermissionResolver.resolve(roles, permission, isPrivate)
    }

    override suspend fun findPolicy(teamId: Long, channelId: Long, roleId: Long): ChannelRolePolicyState? =
        databaseClient.sql(
            """
            SELECT team_id, channel_id, role_id, permissions, state_occurred_at
            FROM tb_channel_role_policies
            WHERE team_id = $1 AND channel_id = $2 AND role_id = $3
            """.trimIndent(),
        )
            .bind(0, teamId)
            .bind(1, channelId)
            .bind(2, roleId)
            .map { it.toPolicyState() }.oneOrNull()

    override suspend fun upsertPolicy(
        teamId: Long,
        channelId: Long,
        roleId: Long,
        permissions: JsonObject,
    ): ChannelRolePolicyState = databaseClient.sql(
        """
            WITH removed_tombstone AS (
                DELETE FROM tb_channel_role_policy_tombstones
                WHERE team_id = $1 AND channel_id = $2 AND role_id = $3
                RETURNING state_occurred_at
            ),
            next_state AS (
                SELECT GREATEST(
                    clock_timestamp(),
                    COALESCE(
                        (SELECT state_occurred_at + INTERVAL '1 microsecond' FROM removed_tombstone),
                        '-infinity'::timestamptz
                    )
                ) AS state_occurred_at
            )
            INSERT INTO tb_channel_role_policies
                (team_id, channel_id, role_id, permissions, state_occurred_at)
            SELECT $1, $2, $3, $4::jsonb, state_occurred_at
            FROM next_state
            ON CONFLICT (team_id, channel_id, role_id)
            DO UPDATE SET
                permissions = EXCLUDED.permissions,
                state_occurred_at = GREATEST(
                    clock_timestamp(),
                    tb_channel_role_policies.state_occurred_at + INTERVAL '1 microsecond',
                    EXCLUDED.state_occurred_at
                ),
                updated_at = clock_timestamp()
            RETURNING team_id, channel_id, role_id, permissions, state_occurred_at
        """.trimIndent(),
    )
        .bind(0, teamId)
        .bind(1, channelId)
        .bind(2, roleId)
        .bind(3, SqlJson(permissions.toString()))
        .map { it.toPolicyState() }.one()

    override suspend fun deletePolicy(teamId: Long, channelId: Long, roleId: Long): ChannelRolePolicyState =
        databaseClient.sql(
            """
            WITH deleted_policy AS (
                DELETE FROM tb_channel_role_policies
                WHERE team_id = $1 AND channel_id = $2 AND role_id = $3
                RETURNING state_occurred_at
            ),
            next_state AS (
                SELECT GREATEST(
                    clock_timestamp(),
                    COALESCE(
                        (SELECT state_occurred_at + INTERVAL '1 microsecond' FROM deleted_policy),
                        '-infinity'::timestamptz
                    ),
                    COALESCE(
                        (
                            SELECT state_occurred_at + INTERVAL '1 microsecond'
                            FROM tb_channel_role_policy_tombstones
                            WHERE team_id = $1 AND channel_id = $2 AND role_id = $3
                        ),
                        '-infinity'::timestamptz
                    )
                ) AS state_occurred_at
            )
            INSERT INTO tb_channel_role_policy_tombstones
                (team_id, channel_id, role_id, state_occurred_at)
            SELECT $1, $2, $3, state_occurred_at
            FROM next_state
            ON CONFLICT (team_id, channel_id, role_id)
            DO UPDATE SET
                state_occurred_at = GREATEST(
                    clock_timestamp(),
                    tb_channel_role_policy_tombstones.state_occurred_at + INTERVAL '1 microsecond',
                    EXCLUDED.state_occurred_at
                ),
                updated_at = clock_timestamp()
            RETURNING team_id, channel_id, role_id, NULL::jsonb AS permissions, state_occurred_at
            """.trimIndent(),
        )
            .bind(0, teamId)
            .bind(1, channelId)
            .bind(2, roleId)
            .map { it.toPolicyState() }.one()

    override suspend fun findPoliciesByRole(teamId: Long, roleId: Long): List<ChannelRolePolicyState> =
        databaseClient.sql(
            """
            SELECT team_id, channel_id, role_id, permissions, state_occurred_at
            FROM tb_channel_role_policies
            WHERE team_id = $1 AND role_id = $2
            ORDER BY channel_id
            FOR UPDATE
            """.trimIndent(),
        )
            .bind(0, teamId)
            .bind(1, roleId)
            .map { it.toPolicyState() }.list()

    override suspend fun findPoliciesByTeam(teamId: Long): List<ChannelRolePolicyState> = databaseClient.sql(
        """
            SELECT team_id, channel_id, role_id, permissions, state_occurred_at
            FROM tb_channel_role_policies
            WHERE team_id = $1
            ORDER BY channel_id, role_id
            FOR UPDATE
        """.trimIndent(),
    )
        .bind(0, teamId)
        .map { it.toPolicyState() }.list()

    override suspend fun findPoliciesByChannel(teamId: Long, channelId: Long): List<ChannelRolePolicyState> =
        databaseClient.sql(
            """
            SELECT team_id, channel_id, role_id, permissions, state_occurred_at
            FROM tb_channel_role_policies
            WHERE team_id = $1 AND channel_id = $2
            ORDER BY role_id
            FOR UPDATE
            """.trimIndent(),
        )
            .bind(0, teamId)
            .bind(1, channelId)
            .map { it.toPolicyState() }.list()

    override suspend fun findOverwritesForRead(teamId: Long, channelId: Long): Map<Long, Map<String, Boolean>> =
        databaseClient.sql(
            """
            SELECT role_id, permissions
            FROM tb_channel_role_policies
            WHERE team_id = $1 AND channel_id = $2
            """.trimIndent(),
        )
            .bind(0, teamId)
            .bind(1, channelId)
            .map { row ->
                row.get<Long>("role_id") to readJsonObject(row.get<SqlJson>("permissions").text)
                    .mapNotNull { (key, value) -> value.booleanOrNull()?.let { key to it } }.toMap()
            }.list().toMap()

    override suspend fun findPolicyPage(
        afterTeamId: Long,
        afterChannelId: Long,
        afterRoleId: Long,
        limit: Int,
    ): List<ChannelRolePolicyState> = databaseClient.sql(
        """
            WITH active_states AS (
                SELECT team_id, channel_id, role_id, permissions, state_occurred_at
                FROM tb_channel_role_policies
                WHERE (team_id, channel_id, role_id) > ($1, $2, $3)
                ORDER BY team_id, channel_id, role_id
                LIMIT $4
                FOR SHARE
            ),
            deleted_states AS (
                SELECT team_id, channel_id, role_id, NULL::jsonb AS permissions, state_occurred_at
                FROM tb_channel_role_policy_tombstones
                WHERE (team_id, channel_id, role_id) > ($1, $2, $3)
                ORDER BY team_id, channel_id, role_id
                LIMIT $4
                FOR SHARE
            ),
            states AS (
                SELECT team_id, channel_id, role_id, permissions, state_occurred_at FROM active_states
                UNION ALL
                SELECT team_id, channel_id, role_id, permissions, state_occurred_at FROM deleted_states
            )
            SELECT team_id, channel_id, role_id, permissions, state_occurred_at
            FROM states
            ORDER BY team_id, channel_id, role_id
            LIMIT $4
        """.trimIndent(),
    )
        .bind(0, afterTeamId)
        .bind(1, afterChannelId)
        .bind(2, afterRoleId)
        .bind(3, limit)
        .map { it.toPolicyState() }.list()

    private fun Row.toPolicyState(): ChannelRolePolicyState = ChannelRolePolicyState(
        teamId = get<Long>("team_id"),
        channelId = get<Long>("channel_id"),
        roleId = get<Long>("role_id"),
        permissions = getOrNull<SqlJson>("permissions")?.text?.let(::readJsonObject),
        stateOccurredAt = get<OffsetDateTime>("state_occurred_at").toInstant(),
    )
}
