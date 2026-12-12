package com.cowork.preference.domain.webhook.repository

import com.cowork.preference.domain.webhook.entity.Webhook
import com.cowork.preference.domain.webhook.model.NewWebhook
import java.time.Instant

interface WebhookRepository {
    suspend fun findAllByChannelId(channelId: Long): List<Webhook>

    suspend fun findByIdForUpdate(webhookId: Long): Webhook?

    suspend fun now(): Instant

    suspend fun create(channelId: Long, actorId: Long, input: NewWebhook, secretHash: String?): Webhook

    suspend fun updateDetails(webhook: Webhook): Webhook

    suspend fun changeMode(webhook: Webhook, target: Boolean, secretHash: String?, now: Instant): Webhook

    suspend fun rotateExecutionId(webhookId: Long): Webhook

    suspend fun delete(webhookId: Long): Webhook

    suspend fun deleteChannel(channelId: Long): List<Webhook>

    suspend fun snapshotPage(afterId: Long, limit: Int): List<Webhook>
}
