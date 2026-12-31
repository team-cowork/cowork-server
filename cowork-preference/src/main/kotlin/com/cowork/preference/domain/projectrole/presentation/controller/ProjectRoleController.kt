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
import com.cowork.preference.global.json.integerOrNull
import com.cowork.preference.global.json.orNull
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.security.RequesterContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.vaxcer.openapi.ApiOperation
import org.vaxcer.openapi.ApiResponse
import org.vaxcer.openapi.Schema
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.DeleteMapping
import org.vaxcer.web.annotation.ExceptionHandler
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.annotation.ResponseStatus
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.ResponseEntity

@Controller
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
    @ApiOperation(summary = "프로젝트 역할 목록 조회", description = "팀 멤버의 프로젝트 read 권한 필요", tags = ["project-role"])
    @ApiResponse(status = 200, description = "프로젝트 역할 목록", inferReturnType = true)
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun getProjectRoles(
        @PathVariable projectId: String,
        requester: RequesterContext?,
    ): List<ProjectRoleResponse> = queryProjectRolesService.execute(
        id(projectId, "projectId"),
        requester.required(),
    ).map(ProjectRoleResponse::from)

    @PostMapping
    @ApiOperation(
        summary = "프로젝트 역할 생성",
        description = "프로젝트 read와 manage_roles 권한 필요. administrator 권한이 없으면 보유한 프로젝트 권한만 부여 가능",
        tags = ["project-role"],
        requestBodyRef = "#/components/schemas/CreateRoleRequest",
    )
    @ApiResponse(status = 201, description = "프로젝트 역할 생성 결과", ref = "#/components/schemas/ProjectRole")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 409, description = "역할 이름 중복")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    @ResponseStatus(201)
    suspend fun createProjectRole(
        @PathVariable("projectId") projectIdText: String,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
    ): ProjectRoleResponse {
        val projectId = id(projectIdText, "projectId")
        val actor = requester.required()
        val request = CreateProjectRoleRequest.from(body)
        val role = createProjectRoleService.execute(projectId, actor, request)
        return ProjectRoleResponse.from(role)
    }

    @DeleteMapping("/{roleName}")
    @ApiOperation(
        summary = "프로젝트 역할 삭제",
        description = "프로젝트 read와 manage_roles 권한 필요. administrator 권한이 없으면 거부 권한이 있는 역할과 관리자 역할 삭제 불가하며 다른 대상의 " +
            "최상위 팀 역할은 본인보다 낮아야 함",
        tags = ["project-role"],
    )
    @ApiResponse(status = 204, description = "삭제 성공")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 404, description = "리소스 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    @ResponseStatus(204)
    suspend fun deleteProjectRole(
        @PathVariable projectId: String,
        requester: RequesterContext?,
        @PathVariable roleName: String,
    ) = deleteProjectRoleService.execute(id(projectId, "projectId"), roleName, requester.required())

    @GetMapping("/members")
    @ApiOperation(summary = "프로젝트 멤버 역할 목록 조회", description = "팀 멤버의 프로젝트 read 권한 필요", tags = ["project-role"])
    @ApiResponse(status = 200, description = "프로젝트 멤버 역할 목록", inferReturnType = true)
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun getProjectMemberRoles(
        @PathVariable projectId: String,
        requester: RequesterContext?,
    ): List<ProjectRoleMemberResponse> = queryProjectMemberRolesService.execute(
        id(projectId, "projectId"),
        requester.required(),
    ).map(ProjectRoleMemberResponse::from)

    @PostMapping("/{roleName}/members")
    @ApiOperation(
        summary = "멤버에게 역할 부여",
        description = "프로젝트 read와 manage_roles 권한 필요. 대상은 팀 멤버로 제한. administrator 권한이 없으면 보유한 권한만 부여 가능하며 대상의 최상위 " +
            "역할은 본인보다 낮아야 하고 관리자 역할 변경 불가",
        tags = ["project-role"],
        requestBodyRef = "#/components/schemas/AssignRoleRequest",
    )
    @ApiResponse(status = 204, description = "부여 성공")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 404, description = "리소스 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    @ResponseStatus(204)
    suspend fun assignProjectRole(
        @PathVariable("projectId") projectIdText: String,
        requester: RequesterContext?,
        @PathVariable roleName: String,
        @RequestBody body: JsonObject?,
    ) {
        val projectId = id(projectIdText, "projectId")
        val actor = requester.required()
        requireNotNull(body) { "Invalid JSON body" }
        val accountId = requireNotNull(body["accountId"].orNull()) { "accountId is required" }
            .let { requireNotNull(it.integerOrNull()) { "accountId는 정수여야 합니다." } }
        assignProjectRoleService.execute(accountId, projectId, roleName, actor)
    }

    @DeleteMapping("/{roleName}/members/{accountId}")
    @ApiOperation(
        summary = "멤버 역할 제거",
        description = "프로젝트 read와 manage_roles 권한 필요. administrator 권한이 없으면 거부 권한이 있는 역할과 관리자 역할 해제 불가하며 다른 대상의 " +
            "최상위 팀 역할은 본인보다 낮아야 함",
        tags = ["project-role"],
    )
    @ApiResponse(status = 204, description = "제거 성공")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    @ResponseStatus(204)
    suspend fun revokeProjectRole(
        @PathVariable("projectId") projectIdText: String,
        requester: RequesterContext?,
        @PathVariable roleName: String,
        @Schema(description = "계정 ID")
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
