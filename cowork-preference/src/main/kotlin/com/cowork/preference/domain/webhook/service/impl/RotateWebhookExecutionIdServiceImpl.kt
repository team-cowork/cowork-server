package com.cowork.preference.domain.webhook.service.impl

import com.cowork.preference.domain.webhook.event.WebhookEvents
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.domain.webhook.security.WebhookUrlSigner
import com.cowork.preference.domain.webhook.service.RotateWebhookExecutionIdService
import com.cowork.preference.domain.webhook.service.WebhookAccess
import com.cowork.preference.domain.webhook.service.WebhookOperationReplay
import com.cowork.preference.domain.webhook.validation.WebhookInput
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class RotateWebhookExecutionIdServiceImpl(
    private val webhookAccess: WebhookAccess,
    private val webhookOperationReplay: WebhookOperationReplay,
    private val webhookUrlSigner: WebhookUrlSigner,
    private val webhookRepository: WebhookRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : RotateWebhookExecutionIdService {
    override suspend fun execute(
        channelId: Long,
        webhookId: Long,
        requester: RequesterContext,
        idempotencyKey: String?,
    ): ObjectNode {
        val key = WebhookInput.idempotencyKey(idempotencyKey)
        webhookAccess.authorize(channelId, requester)
        return preferenceTransactionManager.write {
            webhookAccess.authorize(channelId, requester)
            webhookUrlSigner.requireReady()
            webhookAccess.requireTextChannel(channelId)
            webhookOperationReplay.idempotent(
                requester.userId,
                key,
                "ROTATE_EXECUTION_ID:$channelId:$webhookId",
            ) {
                val current = webhookAccess.requireWebhook(channelId, webhookId)
                val updated = webhookRepository.rotateExecutionId(current.id)
                preferenceOutboxRepository.enqueue(WebhookEvents.webhookState(updated, snapshot = false))
                updated.response()
            }.let(webhookUrlSigner::withExecutionPath)
        }
    }
}
