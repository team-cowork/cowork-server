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
import org.vaxcer.openapi.ApiOperation
import org.vaxcer.openapi.ApiResponse
import org.vaxcer.openapi.Schema
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.ResponseEntity

@Controller
@RequestMapping("/preferences/permissions")
class EffectivePermissionController(private val queryEffectivePermissionsService: QueryEffectivePermissionsService) {

    @GetMapping("/me")
    @ApiOperation(
        summary = "내 유효 권한 조회",
        description = "요청자 본인의 권한을 Preference 정책 원본으로 평가합니다. 각 서비스는 동기화된 정책으로 판정하므로 정책 변경 직후에는 실제 판정과 잠시 다를 수 " +
            "있습니다. 범위 ID를 지정하지 않으면 계정 권한을 반환합니다. 팀, 채널, 프로젝트는 리소스가 속한 팀의 멤버만 조회할 수 있으며, 채널 접근이나 프로젝트 읽기 권한이 없어도 " +
            "거부 사유를 확인할 수 있습니다. 판정 근거에는 요청자가 가진 역할만 포함됩니다. DM 채널은 참여자만 요청할 수 있으며 역할 권한이 없어 지원하지 않습니다.",
        tags = ["preference"],
    )
    @ApiResponse(status = 200, description = "유효 권한", type = EffectivePermissionResponse::class)
    @ApiResponse(status = 400, description = "잘못된 범위, 권한 키 또는 DM 채널")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "리소스가 속한 팀의 멤버 또는 DM 참여자가 아님")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun getMyPermissions(
        requester: RequesterContext?,
        @Schema(description = "팀 권한 조회 대상 팀 ID. channelId, projectId와 함께 지정할 수 없음")
        @RequestParam teamId: String?,
        @Schema(description = "채널 권한 조회 대상 팀 채널 ID. DM 채널은 지원하지 않음")
        @RequestParam channelId: String?,
        @Schema(description = "프로젝트 권한 조회 대상 프로젝트 ID")
        @RequestParam projectId: String?,
        @Schema(description = "쉼표로 구분한 권한 키. 지정하면 해당 권한만 반환", example = "message_read,message_send")
        @RequestParam permissions: String?,
        @Schema(description = "true이면 권한별 판정 근거 포함")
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
