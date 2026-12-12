package com.cowork.preference.domain.webhook.service

import com.cowork.preference.global.security.RequesterContext
import tools.jackson.databind.node.ObjectNode

interface CreateWebhookService {
    suspend fun execute(
        channelId: Long,
        requester: RequesterContext,
        raw: ObjectNode,
        idempotencyKey: String?,
    ): ObjectNode
}
