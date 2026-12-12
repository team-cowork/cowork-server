package com.cowork.preference.domain.projectrole.service

import com.cowork.preference.global.security.RequesterContext

interface AssignProjectRoleService {
    suspend fun execute(accountId: Long, projectId: Long, roleName: String, requester: RequesterContext)
}
