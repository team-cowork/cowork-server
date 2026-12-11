package com.cowork.preference.domain.projectrole.service

import com.cowork.preference.global.security.RequesterContext

interface RevokeProjectRoleService {
    suspend fun execute(accountId: Long, projectId: Long, roleName: String, requester: RequesterContext)
}
