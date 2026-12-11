package com.cowork.preference.domain.teamrole.repository.impl

import com.cowork.preference.domain.access.permission.RolePolicy
import com.cowork.preference.domain.teamrole.model.TeamRoleDefinition
import com.cowork.preference.domain.teamrole.model.TeamRolePermissions
import com.cowork.preference.domain.teamrole.model.TeamRoleState
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.global.json.readJsonObject
import io.vaxcer.core.Repository
import io.vaxcer.data.DatabaseClient
import io.vaxcer.data.Row
import io.vaxcer.data.SortOrder
import io.vaxcer.data.SqlJson
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
internal class TeamRoleRepositoryImpl(private val databaseClient: DatabaseClient) : TeamRoleRepository {
    private val roles = databaseClient.table("tb_team_role_definitions", TeamRoleDefinition::id) {
        json(
            TeamRoleDefinition::permissions,
            { TeamRolePermissions.toJson(it).toString() },
            { TeamRolePermissions.fromStored(readJsonObject(it)) },
        )
    }

    override suspend fun ensureDefaultRole(teamId: Long): TeamRoleDefinition? = databaseClient.sql(
        """
            INSERT INTO tb_team_role_definitions (team_id, name, color_hex, priority, mentionable, permissions, is_default)
            SELECT $1, '@everyone', '#99AAB5', -2147483648, FALSE, $2::jsonb, TRUE
            WHERE NOT EXISTS (SELECT 1 FROM tb_team_role_domain_tombstones WHERE team_id = $1)
            ON CONFLICT (team_id) WHERE is_default DO NOTHING
            RETURNING id, team_id, name, color_hex, priority, mentionable, permissions, created_at, updated_at, is_default
        """.trimIndent(),
    )
        .bind(0, teamId)
        .bind(1, SqlJson(TeamRolePermissions.toJson(TeamRolePermissions.everyone()).toString()))
        .map(roles.rowMapper).oneOrNull()

    override suspend fun ensureManagedPolicy(teamId: Long, owner: Boolean): TeamRoleDefinition? {
        val policy = if (owner) "owner" else "admin"
        return databaseClient.sql(
            """
            INSERT INTO tb_team_role_definitions
                (team_id, name, color_hex, priority, mentionable, permissions, managed_policy)
            SELECT $1, $2, '#99AAB5', $3, FALSE, $4::jsonb, $5
            WHERE NOT EXISTS (SELECT 1 FROM tb_team_role_domain_tombstones WHERE team_id = $1)
            ON CONFLICT (team_id, managed_policy) WHERE managed_policy IS NOT NULL DO NOTHING
            RETURNING id, team_id, name, color_hex, priority, mentionable, permissions, created_at, updated_at, is_default
            """.trimIndent(),
        )
            .bind(0, teamId)
            .bind(1, if (owner) "Owner" else "Admin")
            .bind(2, if (owner) Int.MAX_VALUE else Int.MAX_VALUE - 1)
            .bind(
                3,
                SqlJson(
                    TeamRolePermissions.toJson(
                        if (owner) RolePolicy.owner() else RolePolicy.administrator(),
                    ).toString(),
                ),
            )
            .bind(4, policy)
            .map(roles.rowMapper).oneOrNull()
    }

    override suspend fun findManagedPolicy(teamId: Long, owner: Boolean): TeamRoleDefinition? = databaseClient.sql(
        "SELECT * FROM tb_team_role_definitions WHERE team_id = $1 AND managed_policy = $2",
    )
        .bind(0, teamId)
        .bind(1, if (owner) "owner" else "admin")
        .map(roles.rowMapper).oneOrNull()

    override suspend fun isTeamDeleted(teamId: Long): Boolean = databaseClient.sql(
        "SELECT EXISTS (SELECT 1 FROM tb_team_role_domain_tombstones WHERE team_id = $1) AS deleted",
    )
        .bind(0, teamId)
        .map { it.get<Boolean>("deleted") }.one()

    override suspend fun markTeamDeleted(teamId: Long, occurredAt: Instant) {
        databaseClient.sql(
            """
            INSERT INTO tb_team_role_domain_tombstones (team_id, source_occurred_at)
            VALUES ($1, $2)
            ON CONFLICT (team_id)
            DO UPDATE SET
                source_occurred_at = GREATEST(
                    tb_team_role_domain_tombstones.source_occurred_at,
                    EXCLUDED.source_occurred_at
                ),
                updated_at = now()
            """.trimIndent(),
        )
            .bind(0, teamId)
            .bind(1, occurredAt.atOffset(ZoneOffset.UTC))
            .execute()
    }

    override suspend fun findRoles(teamId: Long): List<TeamRoleDefinition> = roles.find {
        where(TeamRoleDefinition::teamId, teamId)
        orderBy(TeamRoleDefinition::priority, SortOrder.DESC)
        orderBy(TeamRoleDefinition::id)
    }.toList()

    override suspend fun findRole(teamId: Long, roleId: Long): TeamRoleDefinition? = roles.find {
        where(TeamRoleDefinition::teamId, teamId)
        where(TeamRoleDefinition::id, roleId)
    }.singleOrNull()

    override suspend fun findRoleByName(teamId: Long, name: String): TeamRoleDefinition? = databaseClient.sql(
        """
            SELECT id, team_id, name, color_hex, priority, mentionable, permissions, created_at, updated_at, is_default
            FROM tb_team_role_definitions
            WHERE team_id = $1 AND name = $2
            """,
    )
        .bind(0, teamId)
        .bind(1, name)
        .map(roles.rowMapper).oneOrNull()

    override suspend fun findRoleByNameExceptId(teamId: Long, name: String, roleId: Long): TeamRoleDefinition? =
        databaseClient.sql(
            """
            SELECT id, team_id, name, color_hex, priority, mentionable, permissions, created_at, updated_at, is_default
            FROM tb_team_role_definitions
            WHERE team_id = $1 AND name = $2 AND id <> $3
              AND is_default = (SELECT is_default FROM tb_team_role_definitions WHERE id = $3)
            """,
        )
            .bind(0, teamId)
            .bind(1, name)
            .bind(2, roleId)
            .map(roles.rowMapper).oneOrNull()

    override suspend fun insertRole(
        teamId: Long,
        name: String,
        colorHex: String,
        priority: Int,
        mentionable: Boolean,
        permissions: Map<String, Boolean>,
    ): TeamRoleDefinition = databaseClient.sql(
        """
            INSERT INTO tb_team_role_definitions (team_id, name, color_hex, priority, mentionable, permissions)
            VALUES ($1, $2, $3, $4, $5, $6::jsonb)
            RETURNING id, team_id, name, color_hex, priority, mentionable, permissions, created_at, updated_at, is_default
            """,
    )
        .bind(0, teamId)
        .bind(1, name)
        .bind(2, colorHex)
        .bind(3, priority)
        .bind(4, mentionable)
        .bind(5, SqlJson(TeamRolePermissions.toJson(permissions).toString()))
        .map(roles.rowMapper).one()

    override suspend fun updateRole(
        roleId: Long,
        name: String,
        colorHex: String,
        priority: Int,
        mentionable: Boolean,
        permissions: Map<String, Boolean>,
    ): TeamRoleDefinition = databaseClient.sql(
        """
            UPDATE tb_team_role_definitions
            SET name = $1, color_hex = $2, priority = $3, mentionable = $4, permissions = $5::jsonb
            WHERE id = $6
            RETURNING id, team_id, name, color_hex, priority, mentionable, permissions, created_at, updated_at, is_default
            """,
    )
        .bind(0, name)
        .bind(1, colorHex)
        .bind(2, priority)
        .bind(3, mentionable)
        .bind(4, SqlJson(TeamRolePermissions.toJson(permissions).toString()))
        .bind(5, roleId)
        .map(roles.rowMapper).one()

    override suspend fun findAccountRoles(teamId: Long, accountId: Long): List<TeamRoleDefinition> = databaseClient.sql(
        """
            SELECT d.id, d.team_id, d.name, d.color_hex, d.priority, d.mentionable, d.permissions,
                   d.created_at, d.updated_at, d.is_default
            FROM tb_team_role_definitions d
            WHERE d.team_id = $1 AND (d.is_default OR EXISTS (
                SELECT 1 FROM tb_account_team_roles a
                WHERE a.team_id = d.team_id AND a.role_id = d.id AND a.account_id = $2
            ))
        """.trimIndent(),
    )
        .bind(0, teamId)
        .bind(1, accountId)
        .map(roles.rowMapper).list()

    override suspend fun findRolesInMemberTeams(accountId: Long): List<TeamRoleDefinition> = databaseClient.sql(
        """
            SELECT d.id, d.team_id, d.name, d.color_hex, d.priority, d.mentionable, d.permissions,
                   d.created_at, d.updated_at, d.is_default
            FROM tb_team_role_definitions d
            JOIN tb_team_member_projections m ON m.team_id = d.team_id AND m.account_id = $1 AND NOT m.deleted
            WHERE NOT EXISTS (SELECT 1 FROM tb_team_role_domain_tombstones t WHERE t.team_id = d.team_id)
              AND (d.is_default OR EXISTS (
                SELECT 1 FROM tb_account_team_roles a
                WHERE a.team_id = d.team_id AND a.role_id = d.id AND a.account_id = $1
              ))
            ORDER BY d.team_id, d.id
        """.trimIndent(),
    )
        .bind(0, accountId)
        .map(roles.rowMapper).list()

    override suspend fun findRoleStatePage(afterTeamId: Long, afterRoleId: Long, limit: Int): List<TeamRoleState> =
        databaseClient.sql(
            """
            WITH active_states AS (
                SELECT
                    team_id,
                    id AS role_id,
                    name,
                    color_hex,
                    priority,
                    mentionable,
                    is_default,
                    permissions,
                    created_at,
                    updated_at,
                    COALESCE(updated_at, created_at) AS state_occurred_at,
                    FALSE AS deleted
                FROM tb_team_role_definitions
                WHERE (team_id, id) > ($1, $2)
                ORDER BY team_id, id
                LIMIT $3
                FOR SHARE
            ), deleted_states AS (
                SELECT
                    team_id,
                    role_id,
                    NULL::VARCHAR(50) AS name,
                    NULL::VARCHAR(7) AS color_hex,
                    NULL::INTEGER AS priority,
                    NULL::BOOLEAN AS mentionable,
                    FALSE AS is_default,
                    NULL::JSONB AS permissions,
                    NULL::TIMESTAMPTZ AS created_at,
                    NULL::TIMESTAMPTZ AS updated_at,
                    state_occurred_at,
                    TRUE AS deleted
                FROM tb_team_role_tombstones
                WHERE (team_id, role_id) > ($1, $2)
                ORDER BY team_id, role_id
                LIMIT $3
                FOR SHARE
            )
            SELECT * FROM active_states
            UNION ALL
            SELECT * FROM deleted_states
            ORDER BY team_id, role_id
            LIMIT $3
            """.trimIndent(),
        )
            .bind(0, afterTeamId)
            .bind(1, afterRoleId)
            .bind(2, limit)
            .map { it.toTeamRoleState() }.list()

    override suspend fun deleteRoleWithTombstone(
        teamId: Long,
        roleId: Long,
        minimumOccurredAt: Instant,
    ): TeamRoleState {
        val version = databaseClient.sql(
            """
            WITH removed_role AS (
                DELETE FROM tb_team_role_definitions
                WHERE team_id = $1 AND id = $2
                RETURNING COALESCE(updated_at, created_at) AS state_occurred_at
            ), prior_versions AS (
                SELECT state_occurred_at FROM removed_role
                UNION ALL
                SELECT state_occurred_at
                FROM tb_team_role_tombstones
                WHERE team_id = $1 AND role_id = $2
                UNION ALL
                SELECT $3::TIMESTAMPTZ
            ), next_state AS (
                SELECT GREATEST(
                    clock_timestamp(),
                    MAX(state_occurred_at) + INTERVAL '1 microsecond'
                ) AS state_occurred_at
                FROM prior_versions
            ), persisted AS (
                INSERT INTO tb_team_role_tombstones (team_id, role_id, state_occurred_at)
                SELECT $1, $2, state_occurred_at
                FROM next_state
                ON CONFLICT (team_id, role_id)
                DO UPDATE SET
                    state_occurred_at = GREATEST(
                        clock_timestamp(),
                        EXCLUDED.state_occurred_at,
                        tb_team_role_tombstones.state_occurred_at + INTERVAL '1 microsecond'
                    ),
                    updated_at = clock_timestamp()
                RETURNING state_occurred_at
            )
            SELECT state_occurred_at FROM persisted
            """.trimIndent(),
        )
            .bind(0, teamId)
            .bind(1, roleId)
            .bind(2, minimumOccurredAt.atOffset(ZoneOffset.UTC))
            .mapTo<OffsetDateTime>().one()
        return TeamRoleState(
            teamId = teamId,
            roleId = roleId,
            role = null,
            stateOccurredAt = version.toInstant(),
        )
    }

    private fun Row.toTeamRoleState(): TeamRoleState {
        val deleted = get<Boolean>("deleted")
        return TeamRoleState(
            teamId = get<Long>("team_id"),
            roleId = get<Long>("role_id"),
            role = if (deleted) null else toTeamRoleDefinitionFromState(),
            stateOccurredAt = get<OffsetDateTime>("state_occurred_at").toInstant(),
        )
    }

    private fun Row.toTeamRoleDefinitionFromState(): TeamRoleDefinition = TeamRoleDefinition(
        id = get<Long>("role_id"),
        teamId = get<Long>("team_id"),
        name = get<String>("name"),
        colorHex = get<String>("color_hex"),
        priority = get<Int>("priority"),
        mentionable = get<Boolean>("mentionable"),
        isDefault = get<Boolean>("is_default"),
        permissions = TeamRolePermissions.fromStored(readJsonObject(get<SqlJson>("permissions").text)),
        createdAt = get<OffsetDateTime>("created_at"),
        updatedAt = get<OffsetDateTime>("updated_at"),
    )
}
