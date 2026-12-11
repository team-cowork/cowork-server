package com.cowork.preference.domain.projectrole.service

import com.cowork.preference.domain.projectrole.model.ProjectRoleDefinition
import com.cowork.preference.domain.projectrole.presentation.data.request.CreateProjectRoleRequest
import com.cowork.preference.global.security.RequesterContext

interface CreateProjectRoleService {
    suspend fun execute(
        projectId: Long,
        requester: RequesterContext,
        request: CreateProjectRoleRequest,
    ): ProjectRoleDefinition
}
