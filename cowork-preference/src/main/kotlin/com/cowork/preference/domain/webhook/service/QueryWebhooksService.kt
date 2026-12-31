package com.cowork.preference.domain.webhook.service

import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject

interface QueryWebhooksService {
    suspend fun execute(channelId: Long, requester: RequesterContext): List<JsonObject>
}
