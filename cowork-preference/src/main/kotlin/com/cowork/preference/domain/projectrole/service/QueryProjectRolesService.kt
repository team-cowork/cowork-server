package com.cowork.preference.domain.projectrole.service

import com.cowork.preference.domain.projectrole.model.ProjectRoleDefinition
import com.cowork.preference.global.security.RequesterContext

interface QueryProjectRolesService {
    suspend fun execute(projectId: Long, requester: RequesterContext): List<ProjectRoleDefinition>
}
