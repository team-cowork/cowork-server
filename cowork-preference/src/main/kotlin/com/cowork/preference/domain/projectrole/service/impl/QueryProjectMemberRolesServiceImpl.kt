package com.cowork.preference.domain.projectrole.service.impl

import com.cowork.preference.domain.access.service.ProjectAccessGuard
import com.cowork.preference.domain.projectrole.model.AccountProjectRole
import com.cowork.preference.domain.projectrole.repository.ProjectRoleRepository
import com.cowork.preference.domain.projectrole.service.QueryProjectMemberRolesService
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Service

@Service
class QueryProjectMemberRolesServiceImpl(
    private val projectRoleRepository: ProjectRoleRepository,
    private val projectAccessGuard: ProjectAccessGuard,
) : QueryProjectMemberRolesService {
    override suspend fun execute(projectId: Long, requester: RequesterContext): List<AccountProjectRole> {
        projectAccessGuard.requireMember(projectId, requester)
        return projectRoleRepository.findMemberRoles(projectId)
    }
}
