package com.cowork.preference.domain.webhook.service

import com.cowork.preference.domain.webhook.presentation.data.request.UpdateWebhookRequest
import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject

interface UpdateWebhookService {
    suspend fun execute(
        channelId: Long,
        webhookId: Long,
        requester: RequesterContext,
        request: UpdateWebhookRequest,
    ): JsonObject
}
