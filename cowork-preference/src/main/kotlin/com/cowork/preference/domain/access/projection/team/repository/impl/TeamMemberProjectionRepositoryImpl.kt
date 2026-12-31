package com.cowork.preference.domain.access.projection.team.repository.impl

import com.cowork.preference.domain.access.projection.team.model.TeamMemberEvent
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection
import com.cowork.preference.domain.access.projection.team.repository.TeamMemberProjectionRepository
import kotlinx.coroutines.flow.singleOrNull
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.MappedTable
import java.time.ZoneOffset

internal fun DatabaseClient.teamMembers(): MappedTable<TeamMemberProjection> = table(
    "tb_team_member_projections",
    primaryKey = listOf(TeamMemberProjection::teamId, TeamMemberProjection::accountId),
)

@Repository
internal class TeamMemberProjectionRepositoryImpl(private val databaseClient: DatabaseClient) :
    TeamMemberProjectionRepository {
    private val members = databaseClient.teamMembers()

    override suspend fun apply(event: TeamMemberEvent): Boolean {
        val rows = databaseClient.sql(
            """
            INSERT INTO tb_team_member_projections
                (team_id, account_id, built_in_role, deleted, source_occurred_at, authorization_version)
            VALUES ($1, $2, $3, $4, $5, $6)
            ON CONFLICT (team_id, account_id)
            DO UPDATE SET
                built_in_role = EXCLUDED.built_in_role,
                deleted = EXCLUDED.deleted,
                source_occurred_at = EXCLUDED.source_occurred_at,
                authorization_version = CASE
                    WHEN EXCLUDED.source_occurred_at = tb_team_member_projections.source_occurred_at
                        THEN GREATEST(tb_team_member_projections.authorization_version, EXCLUDED.authorization_version)
                    ELSE EXCLUDED.authorization_version
                END
            WHERE EXCLUDED.source_occurred_at > tb_team_member_projections.source_occurred_at
               OR (
                    EXCLUDED.source_occurred_at = tb_team_member_projections.source_occurred_at
                    AND EXCLUDED.deleted = TRUE
                    AND tb_team_member_projections.deleted = FALSE
               )
            """.trimIndent(),
        )
            .bindNullable(0, event.teamId)
            .bind(1, event.userId)
            .bind(2, event.role)
            .bind(3, event.eventType == "DELETE")
            .bind(4, event.occurredAt.atOffset(ZoneOffset.UTC))
            .bind(5, event.authorizationVersion.atOffset(ZoneOffset.UTC))
            .execute()
        return rows == 1L
    }

    override suspend fun findByTeamIdAndAccountIdForShare(teamId: Long, accountId: Long): TeamMemberProjection? =
        findMember(teamId, accountId, lockForShare = true)

    override suspend fun findByTeamIdAndAccountId(teamId: Long, accountId: Long): TeamMemberProjection? =
        findMember(teamId, accountId, lockForShare = false)

    private suspend fun findMember(teamId: Long, accountId: Long, lockForShare: Boolean): TeamMemberProjection? =
        members.find {
            where(TeamMemberProjection::teamId, teamId)
            where(TeamMemberProjection::accountId, accountId)
            if (lockForShare) forShare()
        }.singleOrNull()
}
