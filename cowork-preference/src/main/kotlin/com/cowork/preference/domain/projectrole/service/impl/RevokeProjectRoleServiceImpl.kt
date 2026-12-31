package com.cowork.preference.domain.projectrole.service.impl

import com.cowork.preference.domain.access.repository.InitialResourceAccessRepository
import com.cowork.preference.domain.access.service.ProjectAccessGuard
import com.cowork.preference.domain.projectrole.repository.ProjectAccessStateRepository
import com.cowork.preference.domain.projectrole.repository.ProjectRoleRepository
import com.cowork.preference.domain.projectrole.service.RevokeProjectRoleService
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Service

@Service
class RevokeProjectRoleServiceImpl(
    private val projectRoleRepository: ProjectRoleRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val projectAccessStateRepository: ProjectAccessStateRepository,
    private val initialResourceAccessRepository: InitialResourceAccessRepository,
    private val projectAccessGuard: ProjectAccessGuard,
) : RevokeProjectRoleService {
    override suspend fun execute(accountId: Long, projectId: Long, roleName: String, requester: RequesterContext) {
        preferenceTransactionManager.write {
            projectAccessGuard.requireRoleRemoval(projectId, requester, roleName, accountId)
            projectRoleRepository.removeRole(accountId, projectId, roleName)
            initialResourceAccessRepository.claim("PROJECT", projectId)
            projectAccessStateRepository.refresh(projectId)
        }
    }
}
