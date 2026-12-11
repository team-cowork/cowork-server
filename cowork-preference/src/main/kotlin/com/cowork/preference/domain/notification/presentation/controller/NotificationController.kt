package com.cowork.preference.domain.notification.presentation.controller

import com.cowork.preference.domain.access.exception.AccountOwnershipDeniedException
import com.cowork.preference.domain.access.presentation.auditAuthorizationFailure
import com.cowork.preference.domain.access.presentation.authorizationStatus
import com.cowork.preference.domain.notification.service.QueryChannelNotificationService
import com.cowork.preference.domain.notification.service.UpdateChannelNotificationService
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.web.annotation.ExceptionHandler
import io.vaxcer.web.annotation.GetMapping
import io.vaxcer.web.annotation.PathVariable
import io.vaxcer.web.annotation.PutMapping
import io.vaxcer.web.annotation.RequestBody
import io.vaxcer.web.annotation.RequestMapping
import io.vaxcer.web.annotation.RestController
import io.vaxcer.web.http.HttpRequest
import io.vaxcer.web.http.HttpStatus
import io.vaxcer.web.http.ResponseEntity
import kotlinx.coroutines.CancellationException
import tools.jackson.databind.node.ObjectNode

@RestController
@RequestMapping("/preferences/account/{accountId}/channels/{channelId}/notification")
class NotificationController(
    private val queryChannelNotificationService: QueryChannelNotificationService,
    private val updateChannelNotificationService: UpdateChannelNotificationService,
) {

    @GetMapping
    suspend fun getNotification(
        @PathVariable accountId: String,
        @PathVariable channelId: String,
        requester: RequesterContext?,
    ): ObjectNode = queryChannelNotificationService.execute(
        accountId = pathId(accountId),
        channelId = pathId(channelId),
        requester = requester.required(),
    ).toJson()

    @PutMapping
    suspend fun updateNotification(
        @PathVariable accountId: String,
        @PathVariable channelId: String,
        requester: RequesterContext?,
        @RequestBody body: ObjectNode?,
    ): ObjectNode = updateChannelNotificationService.execute(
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
