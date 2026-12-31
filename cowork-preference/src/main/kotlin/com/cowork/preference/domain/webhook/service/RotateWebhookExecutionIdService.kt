package com.cowork.preference.domain.webhook.service

import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject

interface RotateWebhookExecutionIdService {
    suspend fun execute(
        channelId: Long,
        webhookId: Long,
        requester: RequesterContext,
        idempotencyKey: String?,
    ): JsonObject
}
