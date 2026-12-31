package com.cowork.preference.domain.webhook.repository.impl

import com.cowork.preference.domain.webhook.model.WebhookOperation
import com.cowork.preference.domain.webhook.repository.WebhookOperationRepository
import com.cowork.preference.global.json.readJsonObject
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import java.time.Instant
import java.time.ZoneOffset

@Repository
internal class WebhookOperationRepositoryImpl(private val databaseClient: DatabaseClient) : WebhookOperationRepository {
    private val operations = databaseClient.table(
        "tb_webhook_operations",
        primaryKey = listOf(WebhookOperation::actorId, WebhookOperation::idempotencyKey),
    ) {
        json(WebhookOperation::response, JsonObject::toString, ::readJsonObject)
    }

    override suspend fun findByActorIdAndIdempotencyKey(actorId: Long, key: String): WebhookOperation? =
        operations.find {
            where(WebhookOperation::actorId, actorId)
            where(WebhookOperation::idempotencyKey, key)
        }.singleOrNull()

    override suspend fun clearSecret(actorId: Long, key: String) {
        databaseClient.sql(
            """
            UPDATE tb_webhook_operations SET secret_ciphertext = NULL
            WHERE actor_id = :actorId AND idempotency_key = :key
            """.trimIndent(),
        ).bind("actorId", actorId).bind("key", key).execute()
    }

    override suspend fun clearExpiredSecrets(cutoff: Instant) {
        databaseClient.sql(
            """
            UPDATE tb_webhook_operations SET secret_ciphertext = NULL
            WHERE secret_ciphertext IS NOT NULL AND created_at <= :cutoff
            """.trimIndent(),
        ).bind("cutoff", cutoff.atOffset(ZoneOffset.UTC)).execute()
    }

    override suspend fun save(
        actorId: Long,
        key: String,
        requestHash: String,
        response: JsonObject,
        secretCiphertext: String?,
    ) {
        operations.insert {
            set(WebhookOperation::actorId, actorId)
            set(WebhookOperation::idempotencyKey, key)
            set(WebhookOperation::requestHash, requestHash)
            set(WebhookOperation::response, response)
            set(WebhookOperation::secretCiphertext, secretCiphertext)
        }
    }
}
