package com.cowork.preference.domain.webhook.service

import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.repository.WebhookOperationRepository
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.domain.webhook.security.WebhookSecrets
import com.cowork.preference.global.json.integerOrNull
import com.cowork.preference.global.json.stringOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.vaxcer.core.Component

@Component
class WebhookOperationReplay(
    private val webhookRepository: WebhookRepository,
    private val webhookOperationRepository: WebhookOperationRepository,
    private val webhookSecrets: WebhookSecrets,
) {
    suspend fun clearExpiredReplaySecrets() {
        webhookOperationRepository.clearExpiredSecrets(
            webhookRepository.now().minusSeconds(SECRET_REPLAY_SECONDS),
        )
    }

    suspend fun idempotent(actorId: Long, key: String, request: String, action: suspend () -> JsonObject): JsonObject {
        val hash = WebhookSecrets.hash(request)
        val context = "$actorId:$key:$hash"
        webhookOperationRepository.findByActorIdAndIdempotencyKey(actorId, key)?.let { saved ->
            if (saved.requestHash != hash) throw WebhookRequestException(409, "Idempotency-Key를 다른 요청에 재사용할 수 없습니다.")
            val response = saved.response
            response["id"].integerOrNull()?.let { id ->
                val webhook = webhookRepository.findByIdForUpdate(id)
                val executionId = response["executionId"].stringOrNull()
                if (webhook == null || webhook.deleted ||
                    webhook.channelId != response["channelId"].integerOrNull() ||
                    executionId != webhook.executionId.toString()
                ) {
                    throw WebhookRequestException(409, "웹훅 실행 ID가 변경되었거나 삭제되어 이전 요청을 재생할 수 없습니다.")
                }
            }
            val token = saved.secretCiphertext?.let {
                if (webhookRepository.now() >= saved.createdAt.plusSeconds(SECRET_REPLAY_SECONDS)) {
                    webhookOperationRepository.clearSecret(actorId, key)
                    null
                } else {
                    webhookSecrets.decrypt(it, context)
                }
            }
            return response.withToken(token)
        }
        val response = try {
            action()
        } catch (error: WebhookRequestException) {
            if (error.status != 429) throw error
            buildJsonObject {
                putJsonObject("operationFailure") {
                    put("status", error.status)
                    put("message", error.message)
                    put("nextAllowedAt", error.nextAllowedAt?.toString())
                }
            }
        }
        val encryptedToken = response["token"].stringOrNull()?.let { webhookSecrets.encrypt(it, context) }
        webhookOperationRepository.save(
            actorId,
            key,
            hash,
            response.withToken(null),
            encryptedToken,
        )
        return response
    }

    private fun JsonObject.withToken(token: String?) = JsonObject(this + ("token" to JsonPrimitive(token)))

    companion object {
        private const val SECRET_REPLAY_SECONDS = 24 * 60 * 60L
    }
}
