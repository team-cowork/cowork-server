package com.cowork.preference.domain.projectrole.repository.impl

import com.cowork.preference.domain.access.permission.PolicyRole
import com.cowork.preference.domain.projectrole.model.AccountProjectRole
import com.cowork.preference.domain.projectrole.model.ProjectPermissions
import com.cowork.preference.domain.projectrole.model.ProjectRoleDefinition
import com.cowork.preference.domain.projectrole.repository.ProjectRoleRepository
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.readJsonObject
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.SqlJson
import java.time.OffsetDateTime

@Repository
internal class ProjectRoleRepositoryImpl(private val databaseClient: DatabaseClient) : ProjectRoleRepository {
    private val roles = databaseClient.table(
        "project_role_definition",
        primaryKey = listOf(ProjectRoleDefinition::projectId, ProjectRoleDefinition::roleName),
    ) {
        json(ProjectRoleDefinition::permissions, JsonObject::toString, ::readJsonObject)
    }

    private val memberRoles = databaseClient.table(
        "account_project_role",
        primaryKey = listOf(AccountProjectRole::accountId, AccountProjectRole::projectId, AccountProjectRole::roleName),
    )

    override suspend fun effectivePermissions(projectId: Long, accountId: Long): ProjectPermissions =
        databaseClient.sql(
            "SELECT a.can_read, a.can_write, a.can_manage, a.can_reorder, a.can_channel_archive, " +
                "a.can_board_read, a.can_board_write " +
                "FROM tb_project_access_states a " +
                "JOIN tb_project_lifecycle_projections p ON p.project_id = a.project_id AND NOT p.deleted " +
                "JOIN tb_team_member_projections m ON m.team_id = p.team_id AND m.account_id = a.account_id " +
                "AND NOT m.deleted " +
                "WHERE a.project_id = $1 AND a.account_id = $2 " +
                "AND a.source_authorization_version = " +
                "m.authorization_version",
        )
            .bind(0, projectId)
            .bind(1, accountId)
            .map { row ->
                val read = row.get<Boolean>("can_read")
                val boardRead = read && row.get<Boolean>("can_board_read")
                ProjectPermissions(
                    read,
                    read && row.get<Boolean>("can_write"),
                    read && row.get<Boolean>("can_manage"),
                    read && row.get<Boolean>("can_reorder"),
                    read && row.get<Boolean>("can_channel_archive"),
                    boardRead,
                    boardRead && row.get<Boolean>("can_board_write"),
                )
            }.oneOrNull() ?: ProjectPermissions()

    override suspend fun canRead(projectId: Long, accountId: Long): Boolean =
        effectivePermissions(projectId, accountId).read

    override suspend fun canManage(projectId: Long, accountId: Long): Boolean =
        effectivePermissions(projectId, accountId).manage

    override suspend fun findRoles(projectId: Long): List<ProjectRoleDefinition> =
        roles.findBy(ProjectRoleDefinition::projectId, projectId).toList()

    override suspend fun findRole(projectId: Long, roleName: String): ProjectRoleDefinition? = roles.find {
        where(ProjectRoleDefinition::projectId, projectId)
        where(ProjectRoleDefinition::roleName, roleName)
    }.singleOrNull()

    override suspend fun insertRole(projectId: Long, roleName: String, permissions: JsonObject, priority: Int) {
        roles.insert {
            set(ProjectRoleDefinition::projectId, projectId)
            set(ProjectRoleDefinition::roleName, roleName)
            set(ProjectRoleDefinition::permissions, permissions)
            set(ProjectRoleDefinition::priority, priority)
        }
    }

    override suspend fun deleteRole(projectId: Long, roleName: String) {
        roles.deleteByKey {
            set(ProjectRoleDefinition::projectId, projectId)
            set(ProjectRoleDefinition::roleName, roleName)
        }
    }

    override suspend fun findMemberRoles(projectId: Long): List<AccountProjectRole> =
        memberRoles.findBy(AccountProjectRole::projectId, projectId).toList()

    override suspend fun findAccountRoles(projectId: Long, accountId: Long): List<PolicyRole> = databaseClient.sql(
        "SELECT d.role_name, d.permissions FROM account_project_role a " +
            "JOIN project_role_definition d USING (project_id, role_name) " +
            "WHERE a.project_id = $1 AND a.account_id = $2 ORDER BY d.priority DESC, d.role_name",
    )
        .bind(0, projectId)
        .bind(1, accountId)
        .map { row ->
            PolicyRole(
                roleId = null,
                roleName = row.get<String>("role_name"),
                permissions = readJsonObject(row.get<SqlJson>("permissions").text)
                    .mapNotNull { (key, value) -> value.booleanOrNull()?.let { key to it } }.toMap(),
            )
        }.list()

    override suspend fun assignRole(accountId: Long, projectId: Long, roleName: String) {
        val member = databaseClient.sql(
            "SELECT m.account_id, m.source_occurred_at FROM tb_project_lifecycle_projections p " +
                "JOIN tb_team_member_projections m ON m.team_id = p.team_id " +
                "WHERE p.project_id = $1 AND m.account_id = $2 AND NOT p.deleted AND NOT m.deleted FOR UPDATE OF p FOR SHARE OF m",
        )
            .bind(0, projectId)
            .bind(1, accountId)
            .map { it.get<OffsetDateTime>("source_occurred_at") }.oneOrNull()
        val membershipVersion = requireNotNull(member) { "Target must be an active team member" }
        databaseClient.sql(
            "INSERT INTO account_project_role (account_id, project_id, role_name, source_membership_version) " +
                "VALUES ($1, $2, $3, $4) " +
                "ON CONFLICT (account_id, project_id, role_name) DO UPDATE SET " +
                "source_membership_version = GREATEST(account_project_role.source_membership_version, EXCLUDED.source_membership_version)",
        )
            .bind(0, accountId)
            .bind(1, projectId)
            .bind(2, roleName)
            .bind(3, membershipVersion)
            .execute()
    }

    override suspend fun removeRole(accountId: Long, projectId: Long, roleName: String) {
        memberRoles.deleteByKey {
            set(AccountProjectRole::accountId, accountId)
            set(AccountProjectRole::projectId, projectId)
            set(AccountProjectRole::roleName, roleName)
        }
    }
}
