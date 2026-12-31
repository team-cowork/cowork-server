package com.cowork.preference.domain.accountrole.service

import com.cowork.preference.domain.access.exception.ResourceAccessDeniedException
import com.cowork.preference.domain.accountrole.policy.AccountRolePolicy
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Component

@Component
class AccountRoleAuthorization(
    private val accountRoleRepository: AccountRoleRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
) {
    fun requireGrantablePermissions(permissions: JsonObject, policies: List<Map<String, Boolean>>) {
        if (permissions.any { (action, allowed) ->
                allowed.booleanOrNull() == true && !AccountRolePolicy.allows(policies, action)
            }
        ) {
            throw ResourceAccessDeniedException("보유하지 않은 계정 권한은 부여할 수 없습니다.")
        }
    }

    suspend fun <T> withManagementPermission(
        requester: RequesterContext,
        action: suspend (List<Map<String, Boolean>>) -> T,
    ): T = preferenceTransactionManager.write {
        val policies = accountRoleRepository.findPermissionsByAccountId(requester.userId)
        if (!AccountRolePolicy.allows(policies, AccountRolePolicy.MANAGE_ROLES)) {
            throw ResourceAccessDeniedException("계정 역할을 관리할 권한이 없습니다.")
        }
        action(policies)
    }
}
