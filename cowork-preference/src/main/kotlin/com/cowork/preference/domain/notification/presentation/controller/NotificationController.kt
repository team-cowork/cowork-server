package com.cowork.preference.domain.notification.presentation.controller

import com.cowork.preference.domain.access.exception.AccountOwnershipDeniedException
import com.cowork.preference.domain.access.presentation.auditAuthorizationFailure
import com.cowork.preference.domain.access.presentation.authorizationStatus
import com.cowork.preference.domain.notification.service.QueryChannelNotificationService
import com.cowork.preference.domain.notification.service.UpdateChannelNotificationService
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.security.RequesterContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.vaxcer.openapi.ApiOperation
import org.vaxcer.openapi.ApiResponse
import org.vaxcer.openapi.Schema
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.ExceptionHandler
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.PutMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.ResponseEntity

@Controller
@RequestMapping("/preferences/account/{accountId}/channels/{channelId}/notification")
class NotificationController(
    private val queryChannelNotificationService: QueryChannelNotificationService,
    private val updateChannelNotificationService: UpdateChannelNotificationService,
) {

    @GetMapping
    @ApiOperation(summary = "채널 알림 설정 조회", description = "채널 접근 권한 필요. 본인 알림 설정만 조회 가능", tags = ["notification"])
    @ApiResponse(status = 200, description = "채널 알림 설정", ref = "#/components/schemas/NotificationSettingsResponse")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun getNotification(
        @Schema(description = "계정 ID")
        @PathVariable accountId: String,
        @Schema(description = "채널 ID")
        @PathVariable channelId: String,
        requester: RequesterContext?,
    ): JsonObject = queryChannelNotificationService.execute(
        accountId = pathId(accountId),
        channelId = pathId(channelId),
        requester = requester.required(),
    ).toJson()

    @PutMapping
    @ApiOperation(
        summary = "채널 알림 설정 수정",
        description = "채널 접근 권한 필요. 본인 알림 설정 전체 교체",
        tags = ["notification"],
        requestBodyRef = "#/components/schemas/NotificationSettings",
    )
    @ApiResponse(
        status = 200,
        description = "채널 알림 설정 수정 결과",
        ref = "#/components/schemas/NotificationSettingsResponse",
    )
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun updateNotification(
        @Schema(description = "계정 ID")
        @PathVariable accountId: String,
        @Schema(description = "채널 ID")
        @PathVariable channelId: String,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
    ): JsonObject = updateChannelNotificationService.execute(
        accountId = pathId(accountId),
        channelId = pathId(channelId),
        requester = requester.required(),
        raw = body,
    ).toJson()

    @ExceptionHandler
    fun handleNotificationFailure(error: Throwable, request: HttpRequest): ResponseEntity<Map<String, String>> {
        if (error is CancellationException) throw error
        val status = authorizationStatus(error)?.also { code ->
            val accountDenied = error is AccountOwnershipDeniedException
            val resource = if (accountDenied) "ACCOUNT" else "CHANNEL_NOTIFICATION"
            val id = request.pathVariables[if (accountDenied) "accountId" else "channelId"]?.toLongOrNull()
            val requester = RequesterContext.from(request)
            if (id != null &&
                requester != null
            ) {
                auditAuthorizationFailure(logger(), code, requester.userId, resource, id)
            }
        } ?: if (error is IllegalArgumentException) 400 else 500
        val message = if (status == 500) {
            logger().error("Failed channel notification setting operation", error)
            "채널 알림 설정을 처리할 수 없습니다."
        } else {
            error.message ?: "Internal server error"
        }
        return ResponseEntity.status(HttpStatus.valueOf(status), mapOf("error" to message))
    }

    private fun pathId(value: String): Long = requireNotNull(value.toLongOrNull()) { "Invalid path parameters" }

    private fun RequesterContext?.required(): RequesterContext = requireNotNull(this) {
        "Missing or invalid requester headers"
    }
}
