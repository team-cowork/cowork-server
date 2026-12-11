package com.cowork.preference.domain.webhook.service.impl

import com.cowork.preference.domain.webhook.event.WebhookEvents
import com.cowork.preference.domain.webhook.presentation.data.request.UpdateWebhookRequest
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.domain.webhook.security.WebhookUrlSigner
import com.cowork.preference.domain.webhook.service.UpdateWebhookService
import com.cowork.preference.domain.webhook.service.WebhookAccess
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class UpdateWebhookServiceImpl(
    private val webhookAccess: WebhookAccess,
    private val webhookUrlSigner: WebhookUrlSigner,
    private val webhookRepository: WebhookRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : UpdateWebhookService {
    override suspend fun execute(
        channelId: Long,
        webhookId: Long,
        requester: RequesterContext,
        request: UpdateWebhookRequest,
    ): ObjectNode {
        val input = request.toPatch()
        webhookAccess.authorize(channelId, requester)
        return preferenceTransactionManager.write {
            webhookAccess.authorize(channelId, requester)
            webhookUrlSigner.requireReady()
            webhookAccess.requireTextChannel(channelId)
            val current = webhookAccess.requireWebhook(channelId, webhookId)
            if (input.isEmpty) return@write webhookUrlSigner.withExecutionPath(current.response())
            val updated = webhookRepository.updateDetails(input.applyTo(current))
            preferenceOutboxRepository.enqueue(WebhookEvents.webhookState(updated, snapshot = false))
            webhookUrlSigner.withExecutionPath(updated.response())
        }
    }
}
