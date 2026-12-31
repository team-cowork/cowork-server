package com.cowork.preference.domain.accountrole.service.impl

import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.domain.accountrole.service.QueryAccountRolesService
import org.vaxcer.core.Service

@Service
class QueryAccountRolesServiceImpl(private val accountRoleRepository: AccountRoleRepository) :
    QueryAccountRolesService {
    override suspend fun execute(): List<AccountRoleDefinition> = accountRoleRepository.findAllActive()
}
