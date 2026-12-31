package com.cowork.preference.domain.accountrole.repository

import com.cowork.preference.domain.access.permission.PolicyRole
import com.cowork.preference.domain.accountrole.entity.AccountRoleAssignment
import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import kotlinx.serialization.json.JsonObject

interface AccountRoleRepository {
    suspend fun findActiveByIdForShare(roleId: Long): AccountRoleDefinition?
    suspend fun findAllActive(): List<AccountRoleDefinition>
    suspend fun findPolicyRolesByAccountId(accountId: Long): List<PolicyRole>
    suspend fun findPermissionsByAccountId(accountId: Long): List<Map<String, Boolean>> =
        findPolicyRolesByAccountId(accountId).map(PolicyRole::permissions)

    suspend fun create(name: String, permissions: JsonObject): AccountRoleDefinition
    suspend fun update(roleId: Long, name: String, permissions: JsonObject): AccountRoleDefinition?
    suspend fun softDelete(roleId: Long): AccountRoleDefinition?
    suspend fun saveAssignment(roleId: Long, accountId: Long, deleted: Boolean): AccountRoleAssignment
    suspend fun findAllForShare(): List<AccountRoleDefinition>
    suspend fun findAllAssignmentsForShare(): List<AccountRoleAssignment>
}
