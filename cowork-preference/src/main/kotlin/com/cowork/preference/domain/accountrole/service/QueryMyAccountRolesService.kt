package com.cowork.preference.domain.accountrole.service

import com.cowork.preference.global.security.RequesterContext

interface QueryMyAccountRolesService {
    suspend fun execute(requester: RequesterContext): List<Long>
}
