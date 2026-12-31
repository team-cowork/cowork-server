package com.cowork.preference.domain.accountrole.presentation.controller

import com.cowork.preference.domain.access.exception.ResourceAccessDeniedException
import com.cowork.preference.domain.accountrole.presentation.data.request.AccountRoleRequest
import com.cowork.preference.domain.accountrole.presentation.data.response.AccountRoleResponse
import com.cowork.preference.domain.accountrole.service.AssignAccountRoleService
import com.cowork.preference.domain.accountrole.service.CreateAccountRoleService
import com.cowork.preference.domain.accountrole.service.DeleteAccountRoleService
import com.cowork.preference.domain.accountrole.service.QueryAccountRolesService
import com.cowork.preference.domain.accountrole.service.QueryMemberAccountRolesService
import com.cowork.preference.domain.accountrole.service.QueryMyAccountRolesService
import com.cowork.preference.domain.accountrole.service.RevokeAccountRoleService
import com.cowork.preference.domain.accountrole.service.UpdateAccountRoleService
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.security.RequesterContext
import jakarta.validation.constraints.Positive
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.vaxcer.openapi.ApiOperation
import org.vaxcer.openapi.ApiResponse
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.DeleteMapping
import org.vaxcer.web.annotation.ExceptionHandler
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.PutMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.annotation.ResponseStatus
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.http.HttpHeader
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.ResponseEntity
import org.vaxcer.web.json.JsonCodec
import org.vaxcer.web.validation.ValidationException

@Controller
@RequestMapping("/preferences/account-roles")
class AccountRoleController(
    private val queryAccountRolesService: QueryAccountRolesService,
    private val queryMyAccountRolesService: QueryMyAccountRolesService,
    private val queryMemberAccountRolesService: QueryMemberAccountRolesService,
    private val createAccountRoleService: CreateAccountRoleService,
    private val updateAccountRoleService: UpdateAccountRoleService,
    private val deleteAccountRoleService: DeleteAccountRoleService,
    private val assignAccountRoleService: AssignAccountRoleService,
    private val revokeAccountRoleService: RevokeAccountRoleService,
) {
    @GetMapping
    @ApiOperation(summary = "전역 역할 목록 조회", tags = ["account-role"])
    @ApiResponse(status = 200, description = "성공", inferReturnType = true)
    @ApiResponse(status = 400, description = "잘못된 입력")
    @ApiResponse(status = 401, description = "인증 필요")
    @ApiResponse(status = 403, description = "권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    suspend fun getAccountRoles(requester: RequesterContext): List<AccountRoleResponse> =
        queryAccountRolesService.execute().map(AccountRoleResponse::from)

    @GetMapping("/me")
    @ApiOperation(summary = "내 부여 역할 ID 조회", tags = ["account-role"])
    @ApiResponse(status = 200, description = "성공", inferReturnType = true)
    @ApiResponse(status = 400, description = "잘못된 입력")
    @ApiResponse(status = 401, description = "인증 필요")
    @ApiResponse(status = 403, description = "권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    suspend fun getMyAccountRoles(requester: RequesterContext): List<Long> =
        queryMyAccountRolesService.execute(requester)

    @GetMapping("/members/{accountId}")
    @ApiOperation(
        summary = "사용자 부여 역할 ID 조회",
        description = "본인 조회 또는 manage_account_roles 권한 필요",
        tags = ["account-role"],
    )
    @ApiResponse(status = 200, description = "성공", inferReturnType = true)
    @ApiResponse(status = 400, description = "잘못된 입력")
    @ApiResponse(status = 401, description = "인증 필요")
    @ApiResponse(status = 403, description = "권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    suspend fun getMemberAccountRoles(
        @PathVariable @Positive accountId: Long,
        requester: RequesterContext,
    ): List<Long> = queryMemberAccountRolesService.execute(requester, accountId)

    @PostMapping
    @ApiOperation(
        summary = "전역 역할 생성",
        description = "manage_account_roles 권한 필요. 보유한 권한만 부여 가능",
        tags = ["account-role"],
        requestBodyRef = "#/components/schemas/AccountRoleRequest",
    )
    @ApiResponse(status = 201, description = "성공", ref = "#/components/schemas/AccountRole")
    @ApiResponse(status = 400, description = "잘못된 입력")
    @ApiResponse(status = 401, description = "인증 필요")
    @ApiResponse(status = 403, description = "권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ResponseStatus(201)
    suspend fun createAccountRole(requester: RequesterContext, @RequestBody body: JsonObject?): AccountRoleResponse =
        AccountRoleResponse.from(createAccountRoleService.execute(requester, AccountRoleRequest.from(body)))

    @PutMapping("/{roleId}")
    @ApiOperation(
        summary = "전역 역할 수정",
        description = "manage_account_roles 권한 필요. 보유한 권한만 부여 가능. 이름과 권한 전체 교체",
        tags = ["account-role"],
        requestBodyRef = "#/components/schemas/AccountRoleRequest",
    )
    @ApiResponse(status = 200, description = "성공", ref = "#/components/schemas/AccountRole")
    @ApiResponse(status = 400, description = "잘못된 입력 또는 기본 역할 이름 변경")
    @ApiResponse(status = 401, description = "인증 필요")
    @ApiResponse(status = 403, description = "권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    suspend fun updateAccountRole(
        @PathVariable roleId: String,
        requester: RequesterContext,
        @RequestBody body: JsonObject?,
    ): AccountRoleResponse {
        val request = AccountRoleRequest.from(body)
        val id = requireNotNull(roleId.toLongOrNull()?.takeIf { it > 0 }) { "ID는 양수여야 합니다." }
        return AccountRoleResponse.from(updateAccountRoleService.execute(requester, id, request))
    }

    @DeleteMapping("/{roleId}")
    @ApiOperation(summary = "전역 역할 삭제", description = "manage_account_roles 권한 필요", tags = ["account-role"])
    @ApiResponse(status = 204, description = "성공")
    @ApiResponse(status = 400, description = "잘못된 입력 또는 기본 역할 삭제")
    @ApiResponse(status = 401, description = "인증 필요")
    @ApiResponse(status = 403, description = "권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ResponseStatus(204)
    suspend fun deleteAccountRole(
        @PathVariable(strict = true) @Positive roleId: Long,
        requester: RequesterContext,
    ): ResponseEntity<Unit> {
        deleteAccountRoleService.execute(requester, roleId)
        return noContent()
    }

    @PutMapping("/{roleId}/members/{accountId}")
    @ApiOperation(
        summary = "전역 역할 부여",
        description = "manage_account_roles 권한 필요. 보유한 권한만 부여 가능",
        tags = ["account-role"],
    )
    @ApiResponse(status = 204, description = "성공")
    @ApiResponse(status = 400, description = "잘못된 입력 또는 기본 역할 직접 할당")
    @ApiResponse(status = 401, description = "인증 필요")
    @ApiResponse(status = 403, description = "권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ResponseStatus(204)
    suspend fun assignAccountRole(
        @PathVariable @Positive roleId: Long,
        @PathVariable @Positive accountId: Long,
        requester: RequesterContext,
    ): ResponseEntity<Unit> {
        assignAccountRoleService.execute(requester, roleId, accountId)
        return noContent()
    }

    @DeleteMapping("/{roleId}/members/{accountId}")
    @ApiOperation(summary = "전역 역할 회수", description = "manage_account_roles 권한 필요", tags = ["account-role"])
    @ApiResponse(status = 204, description = "성공")
    @ApiResponse(status = 400, description = "잘못된 입력 또는 기본 역할 회수")
    @ApiResponse(status = 401, description = "인증 필요")
    @ApiResponse(status = 403, description = "권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ResponseStatus(204)
    suspend fun revokeAccountRole(
        @PathVariable @Positive roleId: Long,
        @PathVariable @Positive accountId: Long,
        requester: RequesterContext,
    ): ResponseEntity<Unit> {
        revokeAccountRoleService.execute(requester, roleId, accountId)
        return noContent()
    }

    private fun noContent(): ResponseEntity<Unit> =
        ResponseEntity.noContent().header(HttpHeader.CONTENT_TYPE, JsonCodec.CONTENT_TYPE)

    @ExceptionHandler(BindingException::class, ValidationException::class)
    fun handleBindingFailure(request: HttpRequest): ResponseEntity<Any> {
        if (RequesterContext.from(request) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
        return ResponseEntity.status(HttpStatus.BAD_REQUEST, mapOf("error" to "ID는 양수여야 합니다."))
    }

    @ExceptionHandler
    fun handleAccountRoleFailure(error: Throwable): ResponseEntity<Map<String, String?>> {
        if (error is CancellationException) throw error
        val status = when (error) {
            is ResourceAccessDeniedException -> HttpStatus.FORBIDDEN
            is IllegalArgumentException -> HttpStatus.BAD_REQUEST
            else -> HttpStatus.INTERNAL_SERVER_ERROR
        }
        val message = if (status == HttpStatus.INTERNAL_SERVER_ERROR) {
            logger().error("Failed account role operation", error)
            "계정 역할을 처리할 수 없습니다."
        } else {
            error.message
        }
        return ResponseEntity.status(status, mapOf("error" to message))
    }
}
