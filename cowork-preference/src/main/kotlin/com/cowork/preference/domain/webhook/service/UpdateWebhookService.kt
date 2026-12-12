package com.cowork.preference.domain.webhook.service

import com.cowork.preference.domain.webhook.presentation.data.request.UpdateWebhookRequest
import com.cowork.preference.global.security.RequesterContext
import tools.jackson.databind.node.ObjectNode

interface UpdateWebhookService {
    suspend fun execute(
        channelId: Long,
        webhookId: Long,
        requester: RequesterContext,
        request: UpdateWebhookRequest,
    ): ObjectNode
}
