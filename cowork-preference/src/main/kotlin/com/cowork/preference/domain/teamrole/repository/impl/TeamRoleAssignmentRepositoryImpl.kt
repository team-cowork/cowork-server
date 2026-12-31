package com.cowork.preference.domain.teamrole.repository.impl

import com.cowork.preference.domain.teamrole.model.AccountTeamRole
import com.cowork.preference.domain.teamrole.model.TeamRoleAssignmentState
import com.cowork.preference.domain.teamrole.model.TeamRoleDefinition
import com.cowork.preference.domain.teamrole.model.TeamRoleMemberFence
import com.cowork.preference.domain.teamrole.repository.TeamRoleAssignmentRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.Row
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
internal class TeamRoleAssignmentRepositoryImpl(
    private val databaseClient: DatabaseClient,
    private val teamRoleRepository: TeamRoleRepository,
) : TeamRoleAssignmentRepository {
    override suspend fun findMemberRoles(teamId: Long): List<AccountTeamRole> = databaseClient.sql(
        """
            SELECT account_id, team_id, role_id, source_membership_version, updated_at
            FROM tb_account_team_roles
            WHERE team_id = $1
        """.trimIndent(),
    )
        .bind(0, teamId)
        .map { it.toAccountTeamRole() }.list()

    override suspend fun findAssignment(accountId: Long, teamId: Long, roleId: Long): AccountTeamRole? =
        databaseClient.sql(
            """
            SELECT account_id, team_id, role_id, source_membership_version, updated_at
            FROM tb_account_team_roles
            WHERE account_id = $1 AND team_id = $2 AND role_id = $3
            """.trimIndent(),
        )
            .bind(0, accountId)
            .bind(1, teamId)
            .bind(2, roleId)
            .map { it.toAccountTeamRole() }.oneOrNull()

    override suspend fun findAssignmentStatePage(
        afterTeamId: Long,
        afterAccountId: Long,
        afterRoleId: Long,
        limit: Int,
    ): List<TeamRoleAssignmentState> = databaseClient.sql(
        """
            WITH active_states AS (
                SELECT
                    team_id,
                    account_id,
                    role_id,
                    source_membership_version,
                    updated_at AS state_occurred_at,
                    FALSE AS deleted
                FROM tb_account_team_roles
                WHERE (team_id, account_id, role_id) > ($1, $2, $3)
                ORDER BY team_id, account_id, role_id
                LIMIT $4
                FOR SHARE
            ), deleted_states AS (
                SELECT
                    team_id,
                    account_id,
                    role_id,
                    NULL::TIMESTAMPTZ AS source_membership_version,
                    state_occurred_at,
                    TRUE AS deleted
                FROM tb_team_role_assignment_tombstones
                WHERE (team_id, account_id, role_id) > ($1, $2, $3)
                ORDER BY team_id, account_id, role_id
                LIMIT $4
                FOR SHARE
            )
            SELECT * FROM active_states
            UNION ALL
            SELECT * FROM deleted_states
            ORDER BY team_id, account_id, role_id
            LIMIT $4
        """.trimIndent(),
    )
        .bind(0, afterTeamId)
        .bind(1, afterAccountId)
        .bind(2, afterRoleId)
        .bind(3, limit)
        .map { it.toTeamRoleAssignmentState() }.list()

    override suspend fun findMemberFencePage(
        afterTeamId: Long,
        afterAccountId: Long,
        limit: Int,
    ): List<TeamRoleMemberFence> = databaseClient.sql(
        """
            SELECT team_id, account_id, state_occurred_at
            FROM tb_team_role_member_fences
            WHERE (team_id, account_id) > ($1, $2)
            ORDER BY team_id, account_id
            LIMIT $3
            FOR SHARE
        """.trimIndent(),
    )
        .bind(0, afterTeamId)
        .bind(1, afterAccountId)
        .bind(2, limit)
        .map { it.toTeamRoleMemberFence() }.list()

    override suspend fun assignRole(
        accountId: Long,
        teamId: Long,
        roleId: Long,
        sourceMembershipVersion: Instant,
    ): TeamRoleDefinition {
        databaseClient.sql(
            """
            WITH removed_tombstone AS (
                DELETE FROM tb_team_role_assignment_tombstones
                WHERE team_id = $2 AND account_id = $1 AND role_id = $3
                RETURNING state_occurred_at
            ), prior_versions AS (
                SELECT state_occurred_at FROM removed_tombstone
                UNION ALL
                SELECT state_occurred_at
                FROM tb_team_role_member_fences
                WHERE team_id = $2 AND account_id = $1
                UNION ALL
                SELECT updated_at AS state_occurred_at
                FROM tb_account_team_roles
                WHERE team_id = $2 AND account_id = $1 AND role_id = $3
            ), next_state AS (
                SELECT GREATEST(
                    clock_timestamp(),
                    COALESCE(
                        MAX(state_occurred_at) + INTERVAL '1 microsecond',
                        '-infinity'::TIMESTAMPTZ
                    )
                ) AS state_occurred_at
                FROM prior_versions
            )
            INSERT INTO tb_account_team_roles (
                account_id,
                team_id,
                role_id,
                source_membership_version,
                updated_at
            )
            SELECT $1, $2, $3, $4, state_occurred_at
            FROM next_state
            ON CONFLICT (account_id, team_id, role_id)
            DO UPDATE SET
                source_membership_version = EXCLUDED.source_membership_version,
                updated_at = EXCLUDED.updated_at
            WHERE EXCLUDED.source_membership_version > tb_account_team_roles.source_membership_version
            """,
        )
            .bind(0, accountId)
            .bind(1, teamId)
            .bind(2, roleId)
            .bind(3, sourceMembershipVersion.atOffset(ZoneOffset.UTC))
            .execute()

        return requireNotNull(teamRoleRepository.findRole(teamId, roleId))
    }

    override suspend fun deleteAssignment(
        accountId: Long,
        teamId: Long,
        roleId: Long,
        minimumOccurredAt: Instant,
    ): TeamRoleAssignmentState {
        val version = databaseClient.sql(
            """
            WITH removed_assignment AS (
                DELETE FROM tb_account_team_roles
                WHERE account_id = $1 AND team_id = $2 AND role_id = $3
                RETURNING updated_at
            ), prior_versions AS (
                SELECT updated_at AS state_occurred_at FROM removed_assignment
                UNION ALL
                SELECT state_occurred_at
                FROM tb_team_role_assignment_tombstones
                WHERE team_id = $2 AND account_id = $1 AND role_id = $3
                UNION ALL
                SELECT state_occurred_at
                FROM tb_team_role_member_fences
                WHERE team_id = $2 AND account_id = $1
                UNION ALL
                SELECT $4::TIMESTAMPTZ
            ), next_state AS (
                SELECT GREATEST(
                    clock_timestamp(),
                    MAX(state_occurred_at) + INTERVAL '1 microsecond'
                ) AS state_occurred_at
                FROM prior_versions
            ), persisted AS (
                INSERT INTO tb_team_role_assignment_tombstones (
                    team_id,
                    account_id,
                    role_id,
                    state_occurred_at
                )
                SELECT $2, $1, $3, state_occurred_at
                FROM next_state
                ON CONFLICT (team_id, account_id, role_id)
                DO UPDATE SET
                    state_occurred_at = GREATEST(
                        clock_timestamp(),
                        EXCLUDED.state_occurred_at,
                        tb_team_role_assignment_tombstones.state_occurred_at + INTERVAL '1 microsecond'
                    ),
                    updated_at = clock_timestamp()
                RETURNING state_occurred_at
            )
            SELECT state_occurred_at FROM persisted
            """.trimIndent(),
        )
            .bind(0, accountId)
            .bind(1, teamId)
            .bind(2, roleId)
            .bind(3, minimumOccurredAt.atOffset(ZoneOffset.UTC))
            .mapTo<OffsetDateTime>().one()
        return TeamRoleAssignmentState(
            teamId = teamId,
            accountId = accountId,
            roleId = roleId,
            assignment = null,
            stateOccurredAt = version.toInstant(),
        )
    }

    override suspend fun removeMemberRolesAtOrBefore(
        accountId: Long,
        teamId: Long,
        membershipVersion: Instant,
    ): List<AccountTeamRole> = databaseClient.sql(
        """
            DELETE FROM tb_account_team_roles
            WHERE account_id = $1
              AND team_id = $2
              AND (source_membership_version IS NULL OR source_membership_version <= $3)
            RETURNING account_id, team_id, role_id, source_membership_version, updated_at
        """.trimIndent(),
    )
        .bind(0, accountId)
        .bind(1, teamId)
        .bind(2, membershipVersion.atOffset(ZoneOffset.UTC))
        .map { it.toAccountTeamRole() }.list()

    override suspend fun upsertMemberFence(
        teamId: Long,
        accountId: Long,
        minimumOccurredAt: Instant,
    ): TeamRoleMemberFence = databaseClient.sql(
        """
            WITH next_state AS (
                SELECT GREATEST(
                    clock_timestamp(),
                    $3::TIMESTAMPTZ,
                    COALESCE(
                        (
                            SELECT state_occurred_at + INTERVAL '1 microsecond'
                            FROM tb_team_role_member_fences
                            WHERE team_id = $1 AND account_id = $2
                        ),
                        '-infinity'::TIMESTAMPTZ
                    )
                ) AS state_occurred_at
            ), persisted AS (
                INSERT INTO tb_team_role_member_fences (team_id, account_id, state_occurred_at)
                SELECT $1, $2, state_occurred_at
                FROM next_state
                ON CONFLICT (team_id, account_id)
                DO UPDATE SET
                    state_occurred_at = GREATEST(
                        clock_timestamp(),
                        EXCLUDED.state_occurred_at,
                        tb_team_role_member_fences.state_occurred_at + INTERVAL '1 microsecond'
                    ),
                    updated_at = clock_timestamp()
                RETURNING team_id, account_id, state_occurred_at
            )
            SELECT team_id, account_id, state_occurred_at FROM persisted
        """.trimIndent(),
    )
        .bind(0, teamId)
        .bind(1, accountId)
        .bind(2, minimumOccurredAt.atOffset(ZoneOffset.UTC))
        .map { it.toTeamRoleMemberFence() }.one()

    private fun Row.toAccountTeamRole(): AccountTeamRole = AccountTeamRole(
        accountId = get<Long>("account_id"),
        teamId = get<Long>("team_id"),
        roleId = get<Long>("role_id"),
        sourceMembershipVersion = get<OffsetDateTime>("source_membership_version").toInstant(),
        updatedAt = get<OffsetDateTime>("updated_at"),
    )

    private fun Row.toTeamRoleAssignmentState(): TeamRoleAssignmentState {
        val deleted = get<Boolean>("deleted")
        val stateOccurredAt = get<OffsetDateTime>("state_occurred_at")
        return TeamRoleAssignmentState(
            teamId = get<Long>("team_id"),
            accountId = get<Long>("account_id"),
            roleId = get<Long>("role_id"),
            assignment = if (deleted) {
                null
            } else {
                AccountTeamRole(
                    accountId = get<Long>("account_id"),
                    teamId = get<Long>("team_id"),
                    roleId = get<Long>("role_id"),
                    sourceMembershipVersion = get<OffsetDateTime>("source_membership_version").toInstant(),
                    updatedAt = stateOccurredAt,
                )
            },
            stateOccurredAt = stateOccurredAt.toInstant(),
        )
    }

    private fun Row.toTeamRoleMemberFence(): TeamRoleMemberFence = TeamRoleMemberFence(
        teamId = get<Long>("team_id"),
        accountId = get<Long>("account_id"),
        stateOccurredAt = get<OffsetDateTime>("state_occurred_at").toInstant(),
    )
}
