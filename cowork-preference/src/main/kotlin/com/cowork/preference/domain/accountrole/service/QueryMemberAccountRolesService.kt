package com.cowork.preference.domain.accountrole.service

import com.cowork.preference.global.security.RequesterContext

interface QueryMemberAccountRolesService {
    suspend fun execute(requester: RequesterContext, accountId: Long): List<Long>
}
