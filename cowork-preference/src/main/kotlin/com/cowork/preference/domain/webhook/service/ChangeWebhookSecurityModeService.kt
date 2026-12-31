package com.cowork.preference.domain.webhook.service

import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject

interface ChangeWebhookSecurityModeService {
    suspend fun execute(
        channelId: Long,
        webhookId: Long,
        requester: RequesterContext,
        raw: JsonObject,
        idempotencyKey: String?,
    ): JsonObject
}
