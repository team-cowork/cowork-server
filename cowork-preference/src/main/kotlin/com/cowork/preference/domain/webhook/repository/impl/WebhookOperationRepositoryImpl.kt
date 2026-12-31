package com.cowork.preference.domain.webhook.repository.impl

import com.cowork.preference.domain.webhook.model.WebhookOperation
import com.cowork.preference.domain.webhook.repository.WebhookOperationRepository
import com.cowork.preference.global.json.readJsonObject
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.SqlJson
import java.time.Instant
import java.time.ZoneOffset

@Repository
internal class WebhookOperationRepositoryImpl(private val databaseClient: DatabaseClient) : WebhookOperationRepository {
    override suspend fun findByActorIdAndIdempotencyKey(actorId: Long, key: String): WebhookOperation? =
        databaseClient.sql(
            """
            SELECT request_hash, response, secret_ciphertext, created_at FROM tb_webhook_operations
            WHERE actor_id = :actorId AND idempotency_key = :key
            """.trimIndent(),
        ).bind("actorId", actorId).bind("key", key).map { row ->
            WebhookOperation(
                requestHash = row.get<String>("request_hash"),
                response = readJsonObject(row.get<SqlJson>("response").text),
                secretCiphertext = row.getOrNull<String>("secret_ciphertext"),
                createdAt = row.get<Instant>("created_at"),
            )
        }.oneOrNull()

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
        databaseClient.sql(
            """
            INSERT INTO tb_webhook_operations (actor_id, idempotency_key, request_hash, response, secret_ciphertext)
            VALUES (:actorId, :key, :requestHash, :response::jsonb, :secretCiphertext)
            """.trimIndent(),
        ).bind("actorId", actorId).bind("key", key).bind("requestHash", requestHash)
            .bind("response", response.toString()).bindNullable("secretCiphertext", secretCiphertext).execute()
    }
}
