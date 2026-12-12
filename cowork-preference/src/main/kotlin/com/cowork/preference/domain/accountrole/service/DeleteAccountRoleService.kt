package com.cowork.preference.domain.accountrole.service

import com.cowork.preference.global.security.RequesterContext

interface DeleteAccountRoleService {
    suspend fun execute(requester: RequesterContext, roleId: Long)
}
