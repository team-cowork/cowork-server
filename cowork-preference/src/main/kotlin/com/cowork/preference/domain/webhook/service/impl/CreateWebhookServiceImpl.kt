package com.cowork.preference.domain.webhook.service.impl

import com.cowork.preference.domain.webhook.event.WebhookEvents
import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.domain.webhook.security.WebhookSecrets
import com.cowork.preference.domain.webhook.security.WebhookUrlSigner
import com.cowork.preference.domain.webhook.service.CreateWebhookService
import com.cowork.preference.domain.webhook.service.WebhookAccess
import com.cowork.preference.domain.webhook.service.WebhookOperationReplay
import com.cowork.preference.domain.webhook.validation.WebhookInput
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class CreateWebhookServiceImpl(
    private val webhookAccess: WebhookAccess,
    private val webhookOperationReplay: WebhookOperationReplay,
    private val webhookUrlSigner: WebhookUrlSigner,
    private val webhookRepository: WebhookRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
    private val webhookSecrets: WebhookSecrets,
) : CreateWebhookService {
    override suspend fun execute(
        channelId: Long,
        requester: RequesterContext,
        raw: ObjectNode,
        idempotencyKey: String?,
    ): ObjectNode {
        val input = WebhookInput.create(raw)
        val key = WebhookInput.idempotencyKey(idempotencyKey)
        webhookAccess.authorize(channelId, requester)
        return preferenceTransactionManager.write {
            webhookAccess.authorize(channelId, requester)
            webhookUrlSigner.requireReady()
            webhookAccess.requireTextChannel(channelId)
            webhookOperationReplay.idempotent(
                requester.userId,
                key,
                "CREATE:$channelId:${input.idempotencyPayload()}",
            ) {
                val token = if (input.isSecure) webhookSecrets.generate() else null
                val webhook = webhookRepository.create(
                    channelId,
                    requester.userId,
                    input,
                    token?.let(WebhookSecrets::hash),
                )
                if (webhook.id !in 1..MAX_SAFE_JSON_INTEGER) {
                    throw WebhookRequestException(503, "웹훅 식별자를 발급할 수 없습니다.")
                }
                preferenceOutboxRepository.enqueue(WebhookEvents.webhookState(webhook, snapshot = false))
                webhook.response(token)
            }.let(webhookUrlSigner::withExecutionPath)
        }
    }

    private companion object {
        const val MAX_SAFE_JSON_INTEGER = 9_007_199_254_740_991L
    }
}
