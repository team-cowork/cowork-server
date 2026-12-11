package com.cowork.preference.domain.projectrole.presentation.controller

import com.cowork.preference.domain.access.presentation.auditAuthorizationFailure
import com.cowork.preference.domain.access.presentation.authorizationStatus
import com.cowork.preference.domain.projectrole.exception.ProjectRoleAlreadyExistsException
import com.cowork.preference.domain.projectrole.exception.ProjectRoleNotFoundException
import com.cowork.preference.domain.projectrole.presentation.data.request.CreateProjectRoleRequest
import com.cowork.preference.domain.projectrole.presentation.data.response.ProjectRoleMemberResponse
import com.cowork.preference.domain.projectrole.presentation.data.response.ProjectRoleResponse
import com.cowork.preference.domain.projectrole.service.AssignProjectRoleService
import com.cowork.preference.domain.projectrole.service.CreateProjectRoleService
import com.cowork.preference.domain.projectrole.service.DeleteProjectRoleService
import com.cowork.preference.domain.projectrole.service.QueryProjectMemberRolesService
import com.cowork.preference.domain.projectrole.service.QueryProjectRolesService
import com.cowork.preference.domain.projectrole.service.RevokeProjectRoleService
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.web.annotation.DeleteMapping
import io.vaxcer.web.annotation.ExceptionHandler
import io.vaxcer.web.annotation.GetMapping
import io.vaxcer.web.annotation.PathVariable
import io.vaxcer.web.annotation.PostMapping
import io.vaxcer.web.annotation.RequestBody
import io.vaxcer.web.annotation.RequestMapping
import io.vaxcer.web.annotation.ResponseStatus
import io.vaxcer.web.annotation.RestController
import io.vaxcer.web.http.HttpRequest
import io.vaxcer.web.http.HttpStatus
import io.vaxcer.web.http.ResponseEntity
import kotlinx.coroutines.CancellationException
import tools.jackson.databind.node.ObjectNode

@RestController
@RequestMapping("/preferences/project/{projectId}/roles")
class ProjectRoleController(
    private val queryProjectRolesService: QueryProjectRolesService,
    private val queryProjectMemberRolesService: QueryProjectMemberRolesService,
    private val createProjectRoleService: CreateProjectRoleService,
    private val deleteProjectRoleService: DeleteProjectRoleService,
    private val assignProjectRoleService: AssignProjectRoleService,
    private val revokeProjectRoleService: RevokeProjectRoleService,
) {

    @GetMapping
    suspend fun getProjectRoles(
        @PathVariable projectId: String,
        requester: RequesterContext?,
    ): List<ProjectRoleResponse> = queryProjectRolesService.execute(
        id(projectId, "projectId"),
        requester.required(),
    ).map(ProjectRoleResponse::from)

    @PostMapping
    @ResponseStatus(201)
    suspend fun createProjectRole(
        @PathVariable("projectId") projectIdText: String,
        requester: RequesterContext?,
        @RequestBody body: ObjectNode?,
    ): ProjectRoleResponse {
        val projectId = id(projectIdText, "projectId")
        val actor = requester.required()
        val request = CreateProjectRoleRequest.from(body)
        val role = createProjectRoleService.execute(projectId, actor, request)
        return ProjectRoleResponse.from(role)
    }

    @DeleteMapping("/{roleName}")
    @ResponseStatus(204)
    suspend fun deleteProjectRole(
        @PathVariable projectId: String,
        requester: RequesterContext?,
        @PathVariable roleName: String,
    ) = deleteProjectRoleService.execute(id(projectId, "projectId"), roleName, requester.required())

    @GetMapping("/members")
    suspend fun getProjectMemberRoles(
        @PathVariable projectId: String,
        requester: RequesterContext?,
    ): List<ProjectRoleMemberResponse> = queryProjectMemberRolesService.execute(
        id(projectId, "projectId"),
        requester.required(),
    ).map(ProjectRoleMemberResponse::from)

    @PostMapping("/{roleName}/members")
    @ResponseStatus(204)
    suspend fun assignProjectRole(
        @PathVariable("projectId") projectIdText: String,
        requester: RequesterContext?,
        @PathVariable roleName: String,
        @RequestBody body: ObjectNode?,
    ) {
        val projectId = id(projectIdText, "projectId")
        val actor = requester.required()
        requireNotNull(body) { "Invalid JSON body" }
        val accountId = requireNotNull(body.get("accountId")?.takeUnless { it.isNull }) { "accountId is required" }
        require(accountId.isNumber) { "accountId는 정수여야 합니다." }
        assignProjectRoleService.execute(accountId.longValue(), projectId, roleName, actor)
    }

    @DeleteMapping("/{roleName}/members/{accountId}")
    @ResponseStatus(204)
    suspend fun revokeProjectRole(
        @PathVariable("projectId") projectIdText: String,
        requester: RequesterContext?,
        @PathVariable roleName: String,
        @PathVariable("accountId") accountIdText: String,
    ) {
        val projectId = id(projectIdText, "projectId")
        val accountId = id(accountIdText, "accountId")
        revokeProjectRoleService.execute(accountId, projectId, roleName, requester.required())
    }

    @ExceptionHandler
    fun handleProjectRoleFailure(error: Exception, request: HttpRequest): ResponseEntity<Any> {
        if (error is CancellationException) throw error
        val status = authorizationStatus(error)?.also { status ->
            val projectId = request.pathVariables["projectId"]?.toLongOrNull()
            val requester = RequesterContext.from(request)
            if (projectId != null && requester != null) {
                auditAuthorizationFailure(logger(), status, requester.userId, "PROJECT_ROLE", projectId)
            }
        } ?: when (error) {
            is ProjectRoleAlreadyExistsException -> 409
            is ProjectRoleNotFoundException -> 404
            is IllegalArgumentException -> 400
            else -> 500
        }
        if (status == 500) logger().error("Failed project role operation", error)
        val message = if (status == 500) "프로젝트 역할을 처리할 수 없습니다." else error.message
        return ResponseEntity.status(HttpStatus.valueOf(status), mapOf("error" to (message ?: "Internal server error")))
    }

    private fun id(value: String, name: String): Long = requireNotNull(value.toLongOrNull()) { "Invalid $name" }

    private fun RequesterContext?.required(): RequesterContext = requireNotNull(this) {
        "Missing or invalid requester headers"
    }
}
