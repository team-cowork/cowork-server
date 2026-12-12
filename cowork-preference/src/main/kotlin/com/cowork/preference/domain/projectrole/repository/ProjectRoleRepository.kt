package com.cowork.preference.domain.projectrole.repository

import com.cowork.preference.domain.access.permission.PolicyRole
import com.cowork.preference.domain.projectrole.model.AccountProjectRole
import com.cowork.preference.domain.projectrole.model.ProjectPermissions
import com.cowork.preference.domain.projectrole.model.ProjectRoleDefinition
import tools.jackson.databind.node.ObjectNode

interface ProjectRoleRepository {
    suspend fun effectivePermissions(projectId: Long, accountId: Long): ProjectPermissions

    suspend fun canRead(projectId: Long, accountId: Long): Boolean

    suspend fun canManage(projectId: Long, accountId: Long): Boolean

    suspend fun findRoles(projectId: Long): List<ProjectRoleDefinition>

    suspend fun findRole(projectId: Long, roleName: String): ProjectRoleDefinition?

    suspend fun insertRole(projectId: Long, roleName: String, permissions: ObjectNode, priority: Int)

    suspend fun deleteRole(projectId: Long, roleName: String)

    suspend fun findMemberRoles(projectId: Long): List<AccountProjectRole>

    /** 계정에 부여된 프로젝트 역할을 판정 근거 표시용 이름과 함께 읽는다. */
    suspend fun findAccountRoles(projectId: Long, accountId: Long): List<PolicyRole>

    suspend fun assignRole(accountId: Long, projectId: Long, roleName: String)

    suspend fun removeRole(accountId: Long, projectId: Long, roleName: String)
}
