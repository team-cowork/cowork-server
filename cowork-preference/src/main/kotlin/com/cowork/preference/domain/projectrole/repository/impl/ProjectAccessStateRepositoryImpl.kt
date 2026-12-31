package com.cowork.preference.domain.projectrole.repository.impl

import com.cowork.preference.domain.access.projection.project.entity.ProjectLifecycleProjection
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection
import com.cowork.preference.domain.access.projection.team.repository.impl.teamMembers
import com.cowork.preference.domain.projectrole.model.ProjectPermissions
import com.cowork.preference.domain.projectrole.repository.ProjectAccessStateRepository
import com.cowork.preference.domain.teamrole.repository.impl.DeletedTeam
import com.cowork.preference.domain.teamrole.repository.impl.deletedTeams
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.messaging.event.PreferenceTopics
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.SqlJson
import java.time.Instant
import java.time.ZoneOffset

@Repository
internal class ProjectAccessStateRepositoryImpl(
    private val databaseClient: DatabaseClient,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : ProjectAccessStateRepository {
    private val projects = databaseClient.table(
        "tb_project_lifecycle_projections",
        ProjectLifecycleProjection::projectId,
    )

    private val states = databaseClient.table(
        "tb_project_access_states",
        primaryKey = listOf(ProjectState::projectId, ProjectState::accountId),
    )

    override suspend fun refresh(projectId: Long, accountId: Long?) {
        // Serialize recomputation so concurrent grants/revocations cannot publish an older decision last.
        val project = projects.find {
            where(ProjectLifecycleProjection::projectId, projectId)
            forUpdate()
        }.singleOrNull() ?: return
        val team = loadTeamAccess(project.teamId, accountId)
        refreshProject(accountId, project, team)
    }

    private suspend fun refreshProject(accountId: Long?, project: ProjectLifecycleProjection, team: TeamAccess) {
        val projectId = project.projectId
        val (members, defaults, assigned) = team
        val projectRoles = databaseClient.sql(
            "SELECT a.account_id, d.permissions FROM account_project_role a " +
                "JOIN project_role_definition d USING (project_id, role_name) WHERE a.project_id = $1 " +
                "AND ($2::bigint IS NULL OR a.account_id = $2)",
        )
            .bind(0, projectId)
            .bindNullable(1, accountId)
            .map { it.get<Long>("account_id") to readJsonObject(it.get<SqlJson>("permissions").text) }.list()
            .groupBy({ it.first }, { it.second })
        val existing = states.find {
            where(ProjectState::projectId, projectId)
            if (accountId != null) where(ProjectState::accountId, accountId)
        }.toList().associateBy { it.accountId }
        (members.keys + existing.keys).sorted().forEach { accountId ->
            val member = members[accountId]
            val active = !project.deleted && member != null
            val teamPermissions = defaults + assigned[accountId].orEmpty()
            val projectPermissions = projectRoles[accountId].orEmpty()
            val manager = teamPermissions.any { it["administrator"].booleanOrNull() == true }
            val permissions = if (!active) {
                ProjectPermissions()
            } else {
                ProjectPermissions.resolve(
                    teamPermissions,
                    projectPermissions,
                    manager,
                    isPrivate = project.isPrivate,
                )
            }
            val canReadPrivate =
                active &&
                    ProjectPermissions.resolve(teamPermissions, projectPermissions, manager, isPrivate = true).read
            val previous = existing[accountId]
            val membershipVersion = member?.sourceOccurredAt ?: Instant.EPOCH
            val authorizationVersion = member?.authorizationVersion
            if (previous != null && previous.permissions() == permissions &&
                previous.canReadPrivate == canReadPrivate &&
                previous.sourceMembershipVersion == membershipVersion &&
                previous.sourceAuthorizationVersion == authorizationVersion
            ) {
                return@forEach
            }
            val state = databaseClient.sql(
                """
                INSERT INTO tb_project_access_states
                    (project_id, account_id, can_read, can_write, can_manage, can_reorder, can_channel_archive, can_read_private,
                     source_membership_version, source_authorization_version, can_board_read, can_board_write, state_occurred_at)
                VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, clock_timestamp())
                ON CONFLICT (project_id, account_id) DO UPDATE SET
                    can_read = EXCLUDED.can_read, can_write = EXCLUDED.can_write,
                    can_manage = EXCLUDED.can_manage, can_reorder = EXCLUDED.can_reorder,
                    can_channel_archive = EXCLUDED.can_channel_archive,
                    can_read_private = EXCLUDED.can_read_private,
                    can_board_read = EXCLUDED.can_board_read, can_board_write = EXCLUDED.can_board_write,
                    source_membership_version = EXCLUDED.source_membership_version,
                    source_authorization_version = EXCLUDED.source_authorization_version,
                    state_occurred_at = GREATEST(clock_timestamp(), tb_project_access_states.state_occurred_at + INTERVAL '1 microsecond')
                RETURNING *
                """.trimIndent(),
            )
                .bind(0, projectId)
                .bind(1, accountId)
                .bind(2, permissions.read)
                .bind(3, permissions.write)
                .bind(4, permissions.manage)
                .bind(5, permissions.reorder)
                .bind(6, permissions.channelArchive)
                .bind(7, canReadPrivate)
                .bind(8, membershipVersion.atOffset(ZoneOffset.UTC))
                .bindNullable(9, authorizationVersion?.atOffset(ZoneOffset.UTC))
                .bind(10, permissions.boardRead)
                .bind(11, permissions.boardWrite)
                .mapTo<ProjectState>().one()
            preferenceOutboxRepository.enqueue(event(state))
        }
    }

    override suspend fun refreshTeam(teamId: Long, accountId: Long?) {
        val teamProjects = projects.find {
            where(ProjectLifecycleProjection::teamId, teamId)
            orderBy(ProjectLifecycleProjection::projectId)
            forUpdate()
        }.toList()
        if (teamProjects.isEmpty()) return
        // The caller's ordered outbox transaction keeps shared team inputs stable across project recomputation.
        val team = loadTeamAccess(teamId, accountId)
        teamProjects.forEach { refreshProject(accountId, it, team) }
    }

    private suspend fun loadTeamAccess(teamId: Long, accountId: Long?): TeamAccess {
        val members = databaseClient.teamMembers().find {
            where(TeamMemberProjection::teamId, teamId)
            where(TeamMemberProjection::deleted, false)
            not {
                whereIn(TeamMemberProjection::teamId, databaseClient.deletedTeams(), DeletedTeam::teamId) {
                    where(DeletedTeam::teamId, teamId)
                }
            }
            if (accountId != null) where(TeamMemberProjection::accountId, accountId)
        }.toList().associateBy { it.accountId }
        val teamRoles = databaseClient.sql(
            "SELECT d.permissions, d.is_default, a.account_id FROM tb_team_role_definitions d " +
                "LEFT JOIN tb_account_team_roles a ON a.role_id = d.id AND a.team_id = d.team_id " +
                "AND ($2::bigint IS NULL OR a.account_id = $2) " +
                "WHERE d.team_id = $1 AND (d.is_default OR a.account_id IS NOT NULL)",
        )
            .bind(0, teamId)
            .bindNullable(1, accountId)
            .mapTo<RolePermissions>().list()
        return TeamAccess(
            members,
            teamRoles.filter { it.isDefault }.map { readJsonObject(it.permissions.text) },
            teamRoles.mapNotNull { role ->
                role.accountId?.takeUnless { role.isDefault }?.let { it to readJsonObject(role.permissions.text) }
            }.groupBy({ it.first }, { it.second }),
        )
    }

    override suspend fun removeTeamAssignments(teamId: Long, accountId: Long?, cutoff: Instant?) {
        databaseClient.sql(
            """
            DELETE FROM account_project_role a USING tb_project_lifecycle_projections p
            WHERE p.project_id = a.project_id AND p.team_id = $1
              AND ($2::bigint IS NULL OR a.account_id = $2)
              AND ($3::timestamptz IS NULL OR a.source_membership_version <= $3)
            """.trimIndent(),
        )
            .bind(0, teamId)
            .bindNullable(1, accountId)
            .bindNullable(2, cutoff?.atOffset(ZoneOffset.UTC))
            .execute()
        refreshTeam(teamId, accountId)
    }

    override suspend fun publishSnapshot() {
        projects.find { orderBy(ProjectLifecycleProjection::projectId) }.toList().forEach { refresh(it.projectId) }
        states.find {
            orderBy(ProjectState::projectId)
            orderBy(ProjectState::accountId)
        }.toList().forEach { preferenceOutboxRepository.enqueue(event(it)) }
    }

    private data class RolePermissions(val permissions: SqlJson, val isDefault: Boolean, val accountId: Long?)

    private data class ProjectState(
        val projectId: Long,
        val accountId: Long,
        val sourceMembershipVersion: Instant,
        val sourceAuthorizationVersion: Instant?,
        val stateOccurredAt: Instant,
        val canReadPrivate: Boolean,
        val canRead: Boolean,
        val canWrite: Boolean,
        val canManage: Boolean,
        val canReorder: Boolean,
        val canChannelArchive: Boolean,
        val canBoardRead: Boolean,
        val canBoardWrite: Boolean,
    )

    private fun ProjectState.permissions() = ProjectPermissions(
        canRead,
        canWrite,
        canManage,
        canReorder,
        canChannelArchive,
        canBoardRead,
        canBoardWrite,
    )

    private data class TeamAccess(
        val members: Map<Long, TeamMemberProjection>,
        val defaults: List<JsonObject>,
        val assigned: Map<Long, List<JsonObject>>,
    )

    private fun event(row: ProjectState): PreferenceEvent {
        val projectId = row.projectId
        val accountId = row.accountId
        val version = row.stateOccurredAt
        return PreferenceEvent(
            PreferenceTopics.PROJECT_ACCESS_STATE_TOPIC,
            "$projectId:$accountId",
            buildJsonObject {
                put("eventType", "UPSERT")
                put("projectId", projectId)
                put("accountId", accountId)
                put("read", row.canRead)
                put("write", row.canWrite)
                put("manage", row.canManage)
                put("reorder", row.canReorder)
                put("channelArchive", row.canChannelArchive)
                put("boardRead", row.canBoardRead)
                put("boardWrite", row.canBoardWrite)
                put("readPrivate", row.canReadPrivate)
                put("sourceMembershipVersion", row.sourceMembershipVersion.toString())
                put("sourceAuthorizationVersion", row.sourceAuthorizationVersion?.toString())
                put("occurredAt", version.toString())
            },
            version,
        )
    }
}
