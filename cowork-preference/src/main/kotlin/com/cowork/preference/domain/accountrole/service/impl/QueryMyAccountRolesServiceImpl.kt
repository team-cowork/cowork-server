package com.cowork.preference.domain.accountrole.service.impl

import com.cowork.preference.domain.accountrole.repository.AccountRoleMembershipRepository
import com.cowork.preference.domain.accountrole.service.QueryMyAccountRolesService
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Service

@Service
class QueryMyAccountRolesServiceImpl(
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val accountRoleMembershipRepository: AccountRoleMembershipRepository,
) : QueryMyAccountRolesService {
    override suspend fun execute(requester: RequesterContext): List<Long> =
        preferenceTransactionManager.write { accountRoleMembershipRepository.findRoleIdsByAccountId(requester.userId) }
}
