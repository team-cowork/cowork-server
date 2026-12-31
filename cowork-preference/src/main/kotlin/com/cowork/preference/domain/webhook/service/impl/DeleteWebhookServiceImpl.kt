package com.cowork.preference.domain.webhook.service.impl

import com.cowork.preference.domain.webhook.event.WebhookEvents
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.domain.webhook.service.DeleteWebhookService
import com.cowork.preference.domain.webhook.service.WebhookAccess
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Service

@Service
class DeleteWebhookServiceImpl(
    private val webhookAccess: WebhookAccess,
    private val webhookRepository: WebhookRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : DeleteWebhookService {
    override suspend fun execute(channelId: Long, webhookId: Long, requester: RequesterContext) {
        webhookAccess.authorize(channelId, requester)
        preferenceTransactionManager.write {
            webhookAccess.authorize(channelId, requester)
            webhookAccess.requireTextChannel(channelId, writable = false)
            webhookAccess.requireWebhook(channelId, webhookId)
            val deleted = webhookRepository.delete(webhookId)
            preferenceOutboxRepository.enqueue(WebhookEvents.webhookState(deleted, snapshot = false))
        }
    }
}
