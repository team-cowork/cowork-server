package com.cowork.preference.domain.accountrole.service.impl

import com.cowork.preference.domain.access.exception.ResourceAccessDeniedException
import com.cowork.preference.domain.accountrole.policy.AccountRolePolicy
import com.cowork.preference.domain.accountrole.repository.AccountRoleMembershipRepository
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.domain.accountrole.service.QueryMemberAccountRolesService
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Service

@Service
class QueryMemberAccountRolesServiceImpl(
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val accountRoleRepository: AccountRoleRepository,
    private val accountRoleMembershipRepository: AccountRoleMembershipRepository,
) : QueryMemberAccountRolesService {
    override suspend fun execute(requester: RequesterContext, accountId: Long): List<Long> =
        preferenceTransactionManager.write {
            if (accountId != requester.userId &&
                !AccountRolePolicy.allows(
                    accountRoleRepository.findPermissionsByAccountId(requester.userId),
                    AccountRolePolicy.MANAGE_ROLES,
                )
            ) {
                throw ResourceAccessDeniedException("계정 역할을 조회할 권한이 없습니다.")
            }
            accountRoleMembershipRepository.findRoleIdsByAccountId(accountId)
        }
}
