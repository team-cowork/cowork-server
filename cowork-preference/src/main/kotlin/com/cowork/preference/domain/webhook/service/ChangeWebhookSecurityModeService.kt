package com.cowork.preference.domain.webhook.service

import com.cowork.preference.global.security.RequesterContext
import tools.jackson.databind.node.ObjectNode

interface ChangeWebhookSecurityModeService {
    suspend fun execute(
        channelId: Long,
        webhookId: Long,
        requester: RequesterContext,
        raw: ObjectNode,
        idempotencyKey: String?,
    ): ObjectNode
}
