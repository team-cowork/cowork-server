package com.cowork.preference.domain.webhook.service.impl

import com.cowork.preference.domain.webhook.event.WebhookEvents
import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.policy.WebhookModePolicy
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.domain.webhook.security.WebhookSecrets
import com.cowork.preference.domain.webhook.security.WebhookUrlSigner
import com.cowork.preference.domain.webhook.service.ChangeWebhookSecurityModeService
import com.cowork.preference.domain.webhook.service.WebhookAccess
import com.cowork.preference.domain.webhook.service.WebhookOperationReplay
import com.cowork.preference.domain.webhook.validation.WebhookInput
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode
import java.time.Duration
import java.time.Instant

@Service
class ChangeWebhookSecurityModeServiceImpl(
    private val webhookAccess: WebhookAccess,
    private val webhookOperationReplay: WebhookOperationReplay,
    private val webhookUrlSigner: WebhookUrlSigner,
    private val webhookRepository: WebhookRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
    private val webhookSecrets: WebhookSecrets,
) : ChangeWebhookSecurityModeService {
    override suspend fun execute(
        channelId: Long,
        webhookId: Long,
        requester: RequesterContext,
        raw: ObjectNode,
        idempotencyKey: String?,
    ): ObjectNode {
        val target = WebhookInput.securityMode(raw)
        val key = WebhookInput.idempotencyKey(idempotencyKey)
        webhookAccess.authorize(channelId, requester)
        val response = preferenceTransactionManager.write {
            webhookAccess.authorize(channelId, requester)
            webhookUrlSigner.requireReady()
            webhookAccess.requireTextChannel(channelId)
            webhookOperationReplay.idempotent(requester.userId, key, "MODE:$channelId:$webhookId:$target") {
                val current = webhookAccess.requireWebhook(channelId, webhookId)
                if (current.isSecure == target) return@idempotent current.response()
                val now = webhookRepository.now()
                val retryAfter = WebhookModePolicy.retryAfterSeconds(current, target, now)
                if (retryAfter > 0) {
                    throw WebhookRequestException(
                        429,
                        "웹훅 보안 모드는 변경 후 30초가 지나야 다시 변경할 수 있습니다.",
                        retryAfter,
                        current.modeChangedAt?.plusSeconds(WebhookModePolicy.COOLDOWN_SECONDS),
                    )
                }
                val token = if (target) webhookSecrets.generate() else null
                val updated = webhookRepository.changeMode(
                    current,
                    target,
                    token?.let(WebhookSecrets::hash),
                    now,
                )
                preferenceOutboxRepository.enqueue(WebhookEvents.webhookState(updated, snapshot = false))
                updated.response(token)
            }.let(webhookUrlSigner::withExecutionPath)
        }
        response.get("operationFailure")?.takeUnless { it.isNull }?.asObject()?.let { failure ->
            val nextAllowedAt = failure.get("nextAllowedAt")?.takeUnless {
                it.isNull
            }?.stringValue()?.let(Instant::parse)
            val retryAfter = nextAllowedAt?.let {
                val remaining = Duration.between(Instant.now(), it)
                if (remaining.isNegative ||
                    remaining.isZero
                ) {
                    0
                } else {
                    remaining.seconds + if (remaining.nano > 0) 1 else 0
                }
            }
            throw WebhookRequestException(
                requireNotNull(failure.get("status")?.takeIf { it.isNumber }?.intValue()),
                requireNotNull(failure.get("message")?.stringValue(null)),
                retryAfter,
                nextAllowedAt,
            )
        }
        return response
    }
}
