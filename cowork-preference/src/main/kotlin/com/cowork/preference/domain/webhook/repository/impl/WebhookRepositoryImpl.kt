package com.cowork.preference.domain.webhook.repository.impl

import com.cowork.preference.domain.webhook.entity.Webhook
import com.cowork.preference.domain.webhook.model.NewWebhook
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import org.vaxcer.core.Repository
import org.vaxcer.data.Comparison
import org.vaxcer.data.DatabaseClient
import java.time.Instant
import java.time.ZoneOffset

@Repository
internal class WebhookRepositoryImpl(private val databaseClient: DatabaseClient) : WebhookRepository {
    private val webhooks = databaseClient.table("tb_webhooks", Webhook::id)

    override suspend fun findAllByChannelId(channelId: Long): List<Webhook> = webhooks.find {
        where(Webhook::channelId, channelId)
        where(Webhook::deleted, false)
        orderBy(Webhook::id)
    }.toList()

    override suspend fun findByIdForUpdate(webhookId: Long): Webhook? = webhooks.find {
        where(Webhook::id, webhookId)
        forUpdate()
    }.singleOrNull()

    override suspend fun now(): Instant = databaseClient.sql("SELECT clock_timestamp()").mapTo<Instant>().one()

    override suspend fun create(channelId: Long, actorId: Long, input: NewWebhook, secretHash: String?): Webhook =
        databaseClient.sql(
            """
            INSERT INTO tb_webhooks (channel_id, name, avatar_url, is_secure, secret_hash, is_active, created_by)
            VALUES (:channelId, :name, :avatarUrl, :isSecure, :secretHash, :isActive, :actorId) RETURNING *
            """.trimIndent(),
        )
            .bind("channelId", channelId)
            .bind("name", input.name)
            .bindNullable("avatarUrl", input.avatarUrl)
            .bind("isSecure", input.isSecure)
            .bindNullable("secretHash", secretHash)
            .bind("isActive", input.isActive)
            .bind("actorId", actorId)
            .map(webhooks.rowMapper).one()

    override suspend fun updateDetails(webhook: Webhook): Webhook = databaseClient.sql(
        """
        UPDATE tb_webhooks SET name = :name, avatar_url = :avatarUrl, is_active = :isActive,
            updated_at = GREATEST(clock_timestamp(), updated_at + INTERVAL '1 microsecond')
        WHERE id = :id RETURNING *
        """.trimIndent(),
    )
        .bind("id", webhook.id)
        .bind("name", webhook.name)
        .bindNullable("avatarUrl", webhook.avatarUrl)
        .bind("isActive", webhook.isActive)
        .map(webhooks.rowMapper).one()

    override suspend fun changeMode(webhook: Webhook, target: Boolean, secretHash: String?, now: Instant): Webhook =
        databaseClient.sql(
            """
            UPDATE tb_webhooks SET is_secure = :secure, secret_hash = :hash, mode_changed_at = :now,
                updated_at = GREATEST(clock_timestamp(), updated_at + INTERVAL '1 microsecond')
            WHERE id = :id RETURNING *
            """.trimIndent(),
        )
            .bind("id", webhook.id)
            .bind("secure", target)
            .bindNullable("hash", secretHash)
            .bind("now", now.atOffset(ZoneOffset.UTC))
            .map(webhooks.rowMapper).one()

    override suspend fun rotateExecutionId(webhookId: Long): Webhook = databaseClient.sql(
        """
        UPDATE tb_webhooks SET execution_id = gen_random_uuid(),
            updated_at = GREATEST(clock_timestamp(), updated_at + INTERVAL '1 microsecond')
        WHERE id = :id RETURNING *
        """.trimIndent(),
    )
        .bind("id", webhookId)
        .map(webhooks.rowMapper).one()

    override suspend fun delete(webhookId: Long): Webhook = databaseClient.sql(
        """
        UPDATE tb_webhooks SET deleted = true, is_active = false, secret_hash = NULL,
            updated_at = GREATEST(clock_timestamp(), updated_at + INTERVAL '1 microsecond')
        WHERE id = :id RETURNING *
        """.trimIndent(),
    )
        .bind("id", webhookId)
        .map(webhooks.rowMapper).one()

    override suspend fun deleteChannel(channelId: Long): List<Webhook> = databaseClient.sql(
        """
        UPDATE tb_webhooks SET deleted = true, is_active = false, secret_hash = NULL,
            updated_at = GREATEST(clock_timestamp(), updated_at + INTERVAL '1 microsecond')
        WHERE channel_id = :channelId AND NOT deleted RETURNING *
        """.trimIndent(),
    )
        .bind("channelId", channelId)
        .map(webhooks.rowMapper).list()

    override suspend fun snapshotPage(afterId: Long, limit: Int): List<Webhook> = webhooks.find {
        where(Webhook::id, Comparison.GT, afterId)
        orderBy(Webhook::id)
        limit(limit)
        forShare()
    }.toList()
}
