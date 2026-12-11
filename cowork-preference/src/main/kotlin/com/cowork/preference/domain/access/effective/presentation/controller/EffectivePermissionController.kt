package com.cowork.preference.domain.access.effective.presentation.controller

import com.cowork.preference.domain.access.effective.model.EffectivePermissionQuery
import com.cowork.preference.domain.access.effective.model.PermissionScope
import com.cowork.preference.domain.access.effective.presentation.data.response.EffectivePermissionResponse
import com.cowork.preference.domain.access.effective.service.QueryEffectivePermissionsService
import com.cowork.preference.domain.access.presentation.auditAuthorizationFailure
import com.cowork.preference.domain.access.presentation.authorizationStatus
import com.cowork.preference.global.coroutine.runCatchingCancellable
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.web.annotation.GetMapping
import io.vaxcer.web.annotation.RequestMapping
import io.vaxcer.web.annotation.RequestParam
import io.vaxcer.web.annotation.RestController
import io.vaxcer.web.http.HttpStatus
import io.vaxcer.web.http.ResponseEntity

@RestController
@RequestMapping("/preferences/permissions")
class EffectivePermissionController(private val queryEffectivePermissionsService: QueryEffectivePermissionsService) {

    @GetMapping("/me")
    suspend fun getMyPermissions(
        requester: RequesterContext?,
        @RequestParam teamId: String?,
        @RequestParam channelId: String?,
        @RequestParam projectId: String?,
        @RequestParam permissions: String?,
        @RequestParam explain: String?,
    ): ResponseEntity<Any> {
        if (requester == null) {
            return respondError(401, "인증 정보가 필요합니다.")
        }
        val query = runCatching {
            EffectivePermissionQuery.parse(teamId, channelId, projectId, permissions, explain)
        }.getOrElse {
            return respondError(400, it.message)
        }
        return runCatchingCancellable { queryEffectivePermissionsService.execute(requester, query) }
            .fold(onSuccess = {
                ResponseEntity.ok(EffectivePermissionResponse.from(it))
            }, onFailure = { error -> respondFailure(error, requester, query.scope) })
    }

    private fun respondFailure(
        error: Throwable,
        requester: RequesterContext,
        scope: PermissionScope,
    ): ResponseEntity<Any> {
        val authorizationStatus = authorizationStatus(error)
        if (authorizationStatus != null) {
            val (resource, resourceId) = scope.resource()
            auditAuthorizationFailure(logger(), authorizationStatus, requester.userId, resource, resourceId)
        }
        val status = authorizationStatus ?: if (error is IllegalArgumentException) 400 else 500
        if (status == 500) logger().error("Failed to evaluate effective permissions", error)
        return respondError(status, if (status == 500) "권한을 조회할 수 없습니다." else error.message)
    }

    private fun respondError(status: Int, message: String?): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.valueOf(status), mapOf("error" to (message ?: "권한을 조회할 수 없습니다.")))

    private fun PermissionScope.resource(): Pair<String, Long> = when (this) {
        PermissionScope.Account -> "EFFECTIVE_PERMISSION_ACCOUNT" to 0L
        is PermissionScope.Team -> "EFFECTIVE_PERMISSION_TEAM" to teamId
        is PermissionScope.Channel -> "EFFECTIVE_PERMISSION_CHANNEL" to channelId
        is PermissionScope.Project -> "EFFECTIVE_PERMISSION_PROJECT" to projectId
    }
}
