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
import io.vaxcer.web.annotation.DeleteMapping
import io.vaxcer.web.annotation.ExceptionHandler
import io.vaxcer.web.annotation.GetMapping
import io.vaxcer.web.annotation.PathVariable
import io.vaxcer.web.annotation.PostMapping
import io.vaxcer.web.annotation.PutMapping
import io.vaxcer.web.annotation.RequestBody
import io.vaxcer.web.annotation.RequestMapping
import io.vaxcer.web.annotation.ResponseStatus
import io.vaxcer.web.annotation.RestController
import io.vaxcer.web.error.BindingException
import io.vaxcer.web.http.HttpHeader
import io.vaxcer.web.http.HttpRequest
import io.vaxcer.web.http.HttpStatus
import io.vaxcer.web.http.ResponseEntity
import io.vaxcer.web.json.JsonCodec
import io.vaxcer.web.validation.ValidationException
import jakarta.validation.constraints.Positive
import kotlinx.coroutines.CancellationException
import tools.jackson.databind.node.ObjectNode

@RestController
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
    suspend fun getAccountRoles(requester: RequesterContext): List<AccountRoleResponse> =
        queryAccountRolesService.execute().map(AccountRoleResponse::from)

    @GetMapping("/me")
    suspend fun getMyAccountRoles(requester: RequesterContext): List<Long> =
        queryMyAccountRolesService.execute(requester)

    @GetMapping("/members/{accountId}")
    suspend fun getMemberAccountRoles(
        @PathVariable @Positive accountId: Long,
        requester: RequesterContext,
    ): List<Long> = queryMemberAccountRolesService.execute(requester, accountId)

    @PostMapping
    @ResponseStatus(201)
    suspend fun createAccountRole(requester: RequesterContext, @RequestBody body: ObjectNode?): AccountRoleResponse =
        AccountRoleResponse.from(createAccountRoleService.execute(requester, AccountRoleRequest.from(body)))

    @PutMapping("/{roleId}")
    suspend fun updateAccountRole(
        @PathVariable roleId: String,
        requester: RequesterContext,
        @RequestBody body: ObjectNode?,
    ): AccountRoleResponse {
        val request = AccountRoleRequest.from(body)
        val id = requireNotNull(roleId.toLongOrNull()?.takeIf { it > 0 }) { "ID는 양수여야 합니다." }
        return AccountRoleResponse.from(updateAccountRoleService.execute(requester, id, request))
    }

    @DeleteMapping("/{roleId}")
    suspend fun deleteAccountRole(
        @PathVariable @Positive roleId: Long,
        requester: RequesterContext,
    ): ResponseEntity<Unit> {
        deleteAccountRoleService.execute(requester, roleId)
        return noContent()
    }

    @PutMapping("/{roleId}/members/{accountId}")
    suspend fun assignAccountRole(
        @PathVariable @Positive roleId: Long,
        @PathVariable @Positive accountId: Long,
        requester: RequesterContext,
    ): ResponseEntity<Unit> {
        assignAccountRoleService.execute(requester, roleId, accountId)
        return noContent()
    }

    @DeleteMapping("/{roleId}/members/{accountId}")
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
