package com.cowork.preference.domain.webhook.presentation.controller

import com.cowork.preference.domain.access.presentation.authorizationStatus
import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.presentation.data.request.UpdateWebhookRequest
import com.cowork.preference.domain.webhook.service.ChangeWebhookSecurityModeService
import com.cowork.preference.domain.webhook.service.CreateWebhookService
import com.cowork.preference.domain.webhook.service.DeleteWebhookService
import com.cowork.preference.domain.webhook.service.QueryWebhooksService
import com.cowork.preference.domain.webhook.service.RotateWebhookExecutionIdService
import com.cowork.preference.domain.webhook.service.UpdateWebhookService
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.web.annotation.DeleteMapping
import io.vaxcer.web.annotation.ExceptionHandler
import io.vaxcer.web.annotation.GetMapping
import io.vaxcer.web.annotation.PatchMapping
import io.vaxcer.web.annotation.PathVariable
import io.vaxcer.web.annotation.PostMapping
import io.vaxcer.web.annotation.PutMapping
import io.vaxcer.web.annotation.RequestBody
import io.vaxcer.web.annotation.RequestHeader
import io.vaxcer.web.annotation.RequestMapping
import io.vaxcer.web.annotation.RestController
import io.vaxcer.web.error.BindingException
import io.vaxcer.web.http.HttpRequest
import io.vaxcer.web.http.HttpStatus
import io.vaxcer.web.http.ResponseEntity
import io.vaxcer.web.validation.ValidationException
import jakarta.validation.constraints.Positive
import kotlinx.coroutines.CancellationException
import tools.jackson.databind.node.ObjectNode

@RestController
@RequestMapping("/channels/{channelId}/webhooks")
class WebhookController(
    private val queryWebhooksService: QueryWebhooksService,
    private val createWebhookService: CreateWebhookService,
    private val updateWebhookService: UpdateWebhookService,
    private val deleteWebhookService: DeleteWebhookService,
    private val changeWebhookSecurityModeService: ChangeWebhookSecurityModeService,
    private val rotateWebhookExecutionIdService: RotateWebhookExecutionIdService,
) {

    @GetMapping
    suspend fun getWebhooks(@PathVariable @Positive channelId: Long, requester: RequesterContext?) =
        handle(requester) { actor -> queryWebhooksService.execute(channelId, actor) }

    @PostMapping
    suspend fun createWebhook(
        @PathVariable @Positive channelId: Long,
        requester: RequesterContext?,
        @RequestBody body: ObjectNode?,
        @RequestHeader("Idempotency-Key") key: String?,
    ) = handle(requester, HttpStatus.CREATED) { actor ->
        createWebhookService.execute(channelId, actor, requireBody(body), key)
    }

    @PatchMapping("/{webhookId}")
    suspend fun updateWebhook(
        @PathVariable @Positive channelId: Long,
        @PathVariable @Positive webhookId: Long,
        requester: RequesterContext?,
        @RequestBody body: UpdateWebhookRequest?,
    ) = handle(requester) { actor ->
        updateWebhookService.execute(channelId, webhookId, actor, requireBody(body))
    }

    @DeleteMapping("/{webhookId}")
    suspend fun deleteWebhook(
        @PathVariable @Positive channelId: Long,
        @PathVariable @Positive webhookId: Long,
        requester: RequesterContext?,
    ) = handle(requester, HttpStatus.NO_CONTENT) { actor ->
        deleteWebhookService.execute(channelId, webhookId, actor)
        null
    }

    @PostMapping("/{webhookId}/execution-id")
    suspend fun rotateExecutionId(
        @PathVariable @Positive channelId: Long,
        @PathVariable @Positive webhookId: Long,
        requester: RequesterContext?,
        @RequestHeader("Idempotency-Key") key: String?,
    ) = handle(requester) { actor ->
        rotateWebhookExecutionIdService.execute(channelId, webhookId, actor, key)
    }

    @PutMapping("/{webhookId}/security-mode")
    suspend fun changeSecurityMode(
        @PathVariable @Positive channelId: Long,
        @PathVariable @Positive webhookId: Long,
        requester: RequesterContext?,
        @RequestBody body: ObjectNode?,
        @RequestHeader("Idempotency-Key") key: String?,
    ) = handle(requester) { actor ->
        changeWebhookSecurityModeService.execute(channelId, webhookId, actor, requireBody(body), key)
    }

    private suspend fun handle(
        requester: RequesterContext?,
        successStatus: HttpStatus = HttpStatus.OK,
        action: suspend (RequesterContext) -> Any?,
    ): ResponseEntity<Any> {
        requester ?: throw WebhookRequestException(400, "요청자 정보가 필요합니다.")
        return ResponseEntity(action(requester), successStatus).header("Cache-Control", "no-store")
    }

    @ExceptionHandler(BindingException::class, ValidationException::class)
    fun handleInvalidId(request: HttpRequest): ResponseEntity<Any> {
        val message = if (RequesterContext.from(request) == null) "요청자 정보가 필요합니다." else "올바른 리소스 ID가 필요합니다."
        return handleWebhookFailure(WebhookRequestException(400, message))
    }

    @ExceptionHandler
    fun handleWebhookFailure(error: Exception): ResponseEntity<Any> {
        if (error is CancellationException) throw error
        val status = (error as? WebhookRequestException)?.status ?: authorizationStatus(error) ?: 500
        val message = if (status == 500) "웹훅 요청을 처리할 수 없습니다." else error.message
        if (status == 500) {
            this@WebhookController.logger().error("Failed to process webhook management request", error)
        }
        val failure = error as? WebhookRequestException
        val statusName = when (status) {
            400 -> "400 BAD_REQUEST"
            403 -> "403 FORBIDDEN"
            404 -> "404 NOT_FOUND"
            409 -> "409 CONFLICT"
            429 -> "429 TOO_MANY_REQUESTS"
            503 -> "503 SERVICE_UNAVAILABLE"
            else -> "500 INTERNAL_SERVER_ERROR"
        }
        val data = failure?.retryAfter?.let { retryAfter ->
            mapOf(
                "reason" to "MODE_CHANGE_COOLDOWN",
                "retryAfterSeconds" to retryAfter,
                "nextAllowedAt" to failure.nextAllowedAt?.toString(),
            )
        }
        return ResponseEntity.status(
            HttpStatus.valueOf(status),
            mapOf("code" to status, "status" to statusName, "message" to message, "data" to data),
        ).header("Cache-Control", "no-store").also { response ->
            failure?.retryAfter?.let { response.header("Retry-After", it.toString()) }
        }
    }

    private fun <T : Any> requireBody(body: T?): T = body
        ?: throw WebhookRequestException(400, "올바른 JSON 객체가 필요합니다.")
}
