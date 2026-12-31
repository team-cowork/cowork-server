package com.cowork.preference.domain.projectrole.service.impl

import com.cowork.preference.domain.access.service.ProjectAccessGuard
import com.cowork.preference.domain.projectrole.model.ProjectRoleDefinition
import com.cowork.preference.domain.projectrole.repository.ProjectRoleRepository
import com.cowork.preference.domain.projectrole.service.QueryProjectRolesService
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Service

@Service
class QueryProjectRolesServiceImpl(
    private val projectRoleRepository: ProjectRoleRepository,
    private val projectAccessGuard: ProjectAccessGuard,
) : QueryProjectRolesService {
    override suspend fun execute(projectId: Long, requester: RequesterContext): List<ProjectRoleDefinition> {
        projectAccessGuard.requireMember(projectId, requester)
        return projectRoleRepository.findRoles(projectId)
    }
}
