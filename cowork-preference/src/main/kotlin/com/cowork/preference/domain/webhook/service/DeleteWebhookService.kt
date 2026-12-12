package com.cowork.preference.domain.webhook.service

import com.cowork.preference.global.security.RequesterContext

interface DeleteWebhookService {
    suspend fun execute(channelId: Long, webhookId: Long, requester: RequesterContext)
}
