package com.cowork.preference.domain.webhook.service.impl

import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.domain.webhook.security.WebhookUrlSigner
import com.cowork.preference.domain.webhook.service.QueryWebhooksService
import com.cowork.preference.domain.webhook.service.WebhookAccess
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class QueryWebhooksServiceImpl(
    private val webhookAccess: WebhookAccess,
    private val webhookUrlSigner: WebhookUrlSigner,
    private val webhookRepository: WebhookRepository,
) : QueryWebhooksService {
    override suspend fun execute(channelId: Long, requester: RequesterContext): List<ObjectNode> {
        webhookAccess.authorize(channelId, requester)
        webhookUrlSigner.requireReady()
        webhookAccess.requireTextChannel(channelId, lock = false, writable = false)
        return webhookRepository.findAllByChannelId(channelId).map {
            webhookUrlSigner.withExecutionPath(it.response())
        }
    }
}
