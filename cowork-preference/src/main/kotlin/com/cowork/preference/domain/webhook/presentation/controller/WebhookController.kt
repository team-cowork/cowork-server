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
import jakarta.validation.constraints.Positive
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.vaxcer.openapi.ApiHeader
import org.vaxcer.openapi.ApiOperation
import org.vaxcer.openapi.ApiResponse
import org.vaxcer.openapi.Schema
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.DeleteMapping
import org.vaxcer.web.annotation.ExceptionHandler
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PatchMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.PutMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestHeader
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.annotation.ResponseStatus
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.ResponseEntity
import org.vaxcer.web.validation.ValidationException
import java.math.BigInteger

@Controller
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
    @ApiOperation(summary = "웹훅 목록 조회", tags = ["webhook"])
    @ApiResponse(status = 200, description = "웹훅 목록. token은 null")
    @ApiResponse(status = 400, description = "잘못된 입력")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "채널에 접근할 수 없거나 웹훅 관리 권한 없음")
    @ApiResponse(status = 404, description = "채널 또는 웹훅 없음")
    @ApiResponse(status = 429, description = "요청 한도 초과")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "웹훅 설정 또는 권한 정보 준비 중")
    suspend fun getWebhooks(@PathVariable @Positive channelId: Long, requester: RequesterContext?) =
        handle(requester) { actor -> queryWebhooksService.execute(channelId, actor) }

    @PostMapping
    @ApiOperation(
        summary = "웹훅 생성",
        description = "수신 요청은 executionPath, 관리 요청은 id 사용. 보안 모드에서는 X-Webhook-Secret 헤더에 token 지정. 공개 모드는 비밀키 없음",
        tags = ["webhook"],
    )
    @ApiResponse(status = 201, description = "생성된 웹훅과 서명된 수신 경로", ref = "#/components/schemas/Webhook")
    @ApiResponse(status = 400, description = "잘못된 입력")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "채널에 접근할 수 없거나 웹훅 관리 권한 없음")
    @ApiResponse(status = 404, description = "채널 또는 웹훅 없음")
    @ApiResponse(status = 409, description = "Idempotency-Key 재사용 또는 재발급 또는 삭제로 폐기된 요청 결과 또는 보관된 채널")
    @ApiResponse(status = 429, description = "요청 한도 초과")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "웹훅 설정 또는 권한 정보 준비 중")
    @ResponseStatus(201)
    suspend fun createWebhook(
        @PathVariable @Positive channelId: Long,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
        @Schema(description = "요청자별 고유 키. 같은 요청은 결과 재사용. 비밀키는 발급 후 24시간 미만에만 재반환하며 이후 token은 null. 요청 기록은 유지")
        @RequestHeader("Idempotency-Key") key: String?,
    ) = handle(requester, HttpStatus.CREATED) { actor ->
        createWebhookService.execute(channelId, actor, requireBody(body), key)
    }

    @PatchMapping("/{webhookId}")
    @ApiOperation(
        summary = "웹훅 이름, 아바타, 활성 상태 수정",
        description = "avatarUrl이 null이면 아바타 제거. isSecure 변경은 전용 API 사용",
        tags = ["webhook"],
    )
    @ApiResponse(status = 200, description = "수정된 웹훅. token은 null", ref = "#/components/schemas/Webhook")
    @ApiResponse(status = 400, description = "잘못된 입력 또는 isSecure 사용")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "채널에 접근할 수 없거나 웹훅 관리 권한 없음")
    @ApiResponse(status = 404, description = "채널 또는 웹훅 없음")
    @ApiResponse(status = 409, description = "보관된 채널은 변경할 수 없음")
    @ApiResponse(status = 429, description = "요청 한도 초과")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "웹훅 설정 또는 권한 정보 준비 중")
    suspend fun updateWebhook(
        @PathVariable @Positive channelId: Long,
        @PathVariable @Positive webhookId: Long,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
    ) = handle(requester) { actor ->
        updateWebhookService.execute(channelId, webhookId, actor, UpdateWebhookRequest(requireBody(body)))
    }

    @DeleteMapping("/{webhookId}")
    @ApiOperation(summary = "웹훅 삭제", tags = ["webhook"])
    @ApiResponse(status = 204, description = "삭제 완료")
    @ApiResponse(status = 400, description = "잘못된 입력")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "채널에 접근할 수 없거나 웹훅 관리 권한 없음")
    @ApiResponse(status = 404, description = "채널 또는 웹훅 없음")
    @ApiResponse(status = 429, description = "요청 한도 초과")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "웹훅 설정 또는 권한 정보 준비 중")
    @ResponseStatus(204)
    suspend fun deleteWebhook(
        @PathVariable @Positive channelId: Long,
        @PathVariable @Positive webhookId: Long,
        requester: RequesterContext?,
    ) = handle(requester, HttpStatus.NO_CONTENT) { actor ->
        deleteWebhookService.execute(channelId, webhookId, actor)
        null
    }

    @PostMapping("/{webhookId}/execution-id")
    @ApiOperation(
        summary = "웹훅 실행 ID 재발급",
        description = "channel_manage 권한 필요. 대기 없이 실행 ID와 서명 경로 재발급. 보안 모드 변경 제한 시간은 유지. 이전 URL은 채팅 서비스 반영 후 " +
            "무효화되며 진행 중인 요청은 완료 가능",
        tags = ["webhook"],
    )
    @ApiResponse(status = 200, description = "재발급된 웹훅. token은 null", ref = "#/components/schemas/Webhook")
    @ApiResponse(status = 400, description = "잘못된 입력")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "채널에 접근할 수 없거나 웹훅 관리 권한 없음")
    @ApiResponse(status = 404, description = "채널 또는 웹훅 없음")
    @ApiResponse(status = 409, description = "Idempotency-Key 재사용 또는 재발급 또는 삭제로 폐기된 요청 결과 또는 보관된 채널")
    @ApiResponse(status = 429, description = "요청 한도 초과")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "웹훅 설정 또는 권한 정보 준비 중")
    suspend fun rotateExecutionId(
        @PathVariable @Positive channelId: Long,
        @PathVariable @Positive webhookId: Long,
        requester: RequesterContext?,
        @Schema(description = "요청자별 고유 키. 같은 요청은 실행 ID 재사용")
        @RequestHeader("Idempotency-Key") key: String?,
    ) = handle(requester) { actor ->
        rotateWebhookExecutionIdService.execute(channelId, webhookId, actor, key)
    }

    @PutMapping("/{webhookId}/security-mode")
    @ApiOperation(
        summary = "웹훅 보안 모드 변경",
        description = "channel_manage 권한 필요. 첫 변경은 즉시 가능하며 이후 변경 간격은 30초. 같은 모드는 비밀키와 제한 시간 유지. 간격 제한 후 재시도는 새 " +
            "Idempotency-Key 필요",
        tags = ["webhook"],
    )
    @ApiResponse(status = 200, description = "변경된 웹훅. 보안 모드 활성화 시 token 반환", ref = "#/components/schemas/Webhook")
    @ApiResponse(status = 400, description = "잘못된 입력")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "채널에 접근할 수 없거나 웹훅 관리 권한 없음")
    @ApiResponse(status = 404, description = "채널 또는 웹훅 없음")
    @ApiResponse(status = 409, description = "Idempotency-Key 재사용 또는 재발급 또는 삭제로 폐기된 요청 결과 또는 보관된 채널")
    @ApiResponse(
        status = 429,
        description = "요청 한도 또는 보안 모드 변경 간격 제한",
        headers = [ApiHeader(name = "Retry-After", type = BigInteger::class, description = "다음 새 변경 요청까지 남은 초")],
    )
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "웹훅 설정 또는 권한 정보 준비 중")
    suspend fun changeSecurityMode(
        @PathVariable @Positive channelId: Long,
        @PathVariable @Positive webhookId: Long,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
        @Schema(description = "요청자별 고유 키. 같은 요청은 결과 재사용. 비밀키는 발급 후 24시간 미만에만 재반환하며 이후 token은 null. 요청 기록은 유지")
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

    private fun requireBody(body: JsonObject?): JsonObject = body
        ?: throw WebhookRequestException(400, "올바른 JSON 객체가 필요합니다.")
}
