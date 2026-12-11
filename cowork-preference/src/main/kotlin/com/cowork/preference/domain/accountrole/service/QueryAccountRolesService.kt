package com.cowork.preference.domain.accountrole.service

import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition

interface QueryAccountRolesService {
    suspend fun execute(): List<AccountRoleDefinition>
}
