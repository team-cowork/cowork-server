package com.cowork.preference.domain.projectrole.service.impl

import com.cowork.preference.domain.access.repository.InitialResourceAccessRepository
import com.cowork.preference.domain.access.service.ProjectAccessGuard
import com.cowork.preference.domain.projectrole.exception.ProjectRoleAlreadyExistsException
import com.cowork.preference.domain.projectrole.model.ProjectPermissions
import com.cowork.preference.domain.projectrole.model.ProjectRoleDefinition
import com.cowork.preference.domain.projectrole.presentation.data.request.CreateProjectRoleRequest
import com.cowork.preference.domain.projectrole.repository.ProjectRoleRepository
import com.cowork.preference.domain.projectrole.service.CreateProjectRoleService
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.security.RequesterContext
import com.cowork.preference.global.validation.requireValid
import jakarta.validation.Validator
import org.vaxcer.core.Service

@Service
class CreateProjectRoleServiceImpl(
    private val projectRoleRepository: ProjectRoleRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val initialResourceAccessRepository: InitialResourceAccessRepository,
    private val projectAccessGuard: ProjectAccessGuard,
    private val validator: Validator,
) : CreateProjectRoleService {
    override suspend fun execute(
        projectId: Long,
        requester: RequesterContext,
        request: CreateProjectRoleRequest,
    ): ProjectRoleDefinition {
        validator.requireValid(request)
        val (roleName, permissions, priority) = request
        require(
            permissions.all { (key, value) -> key in ProjectPermissions.ROLE_KEYS && value.booleanOrNull() != null },
        ) {
            "Project permissions must use read, write, manage, reorder, channel_archive, board_read or board_write boolean values"
        }
        preferenceTransactionManager.write {
            projectAccessGuard.requireRoleCreation(projectId, requester, permissions)
            if (projectRoleRepository.findRole(projectId, roleName) !=
                null
            ) {
                throw ProjectRoleAlreadyExistsException()
            }
            projectRoleRepository.insertRole(projectId, roleName, permissions, priority)
            initialResourceAccessRepository.claim("PROJECT", projectId)
            Unit
        }
        return ProjectRoleDefinition(projectId, roleName, permissions, priority)
    }
}
