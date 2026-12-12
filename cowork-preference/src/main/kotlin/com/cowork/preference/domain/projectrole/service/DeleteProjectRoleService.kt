package com.cowork.preference.domain.projectrole.service

import com.cowork.preference.global.security.RequesterContext

interface DeleteProjectRoleService {
    suspend fun execute(projectId: Long, roleName: String, requester: RequesterContext)
}
