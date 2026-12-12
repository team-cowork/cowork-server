package com.cowork.preference.domain.webhook.service

import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.repository.WebhookOperationRepository
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.domain.webhook.security.WebhookSecrets
import com.cowork.preference.global.json.jsonMapper
import io.vaxcer.core.Component
import tools.jackson.databind.node.ObjectNode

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

    suspend fun idempotent(actorId: Long, key: String, request: String, action: suspend () -> ObjectNode): ObjectNode {
        val hash = WebhookSecrets.hash(request)
        val context = "$actorId:$key:$hash"
        webhookOperationRepository.findByActorIdAndIdempotencyKey(actorId, key)?.let { saved ->
            if (saved.requestHash != hash) throw WebhookRequestException(409, "Idempotency-Key를 다른 요청에 재사용할 수 없습니다.")
            val response = saved.response.deepCopy()
            response.get("id")?.takeUnless { it.isNull }?.longValue()?.let { id ->
                val webhook = webhookRepository.findByIdForUpdate(id)
                val executionId = response.get("executionId")?.stringValue(null)
                if (webhook == null || webhook.deleted ||
                    webhook.channelId != response.get("channelId")?.takeIf { it.isNumber }?.longValue() ||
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
            return response.put("token", token)
        }
        val response = try {
            action()
        } catch (error: WebhookRequestException) {
            if (error.status != 429) throw error
            jsonMapper.createObjectNode().set(
                "operationFailure",
                jsonMapper.createObjectNode()
                    .put("status", error.status).put("message", error.message)
                    .put("nextAllowedAt", error.nextAllowedAt?.toString()),
            )
        }
        val encryptedToken = response.get("token")?.takeUnless {
            it.isNull
        }?.stringValue()?.let { webhookSecrets.encrypt(it, context) }
        webhookOperationRepository.save(
            actorId,
            key,
            hash,
            response.deepCopy().putNull("token"),
            encryptedToken,
        )
        return response
    }

    companion object {
        private const val SECRET_REPLAY_SECONDS = 24 * 60 * 60L
    }
}
