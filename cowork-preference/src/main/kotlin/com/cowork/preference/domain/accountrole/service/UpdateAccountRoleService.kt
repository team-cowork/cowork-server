package com.cowork.preference.domain.accountrole.service

import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import com.cowork.preference.domain.accountrole.presentation.data.request.AccountRoleRequest
import com.cowork.preference.global.security.RequesterContext

interface UpdateAccountRoleService {
    suspend fun execute(requester: RequesterContext, roleId: Long, request: AccountRoleRequest): AccountRoleDefinition
}
