package com.cowork.preference.domain.webhook.repository

import com.cowork.preference.domain.webhook.model.WebhookOperation
import tools.jackson.databind.node.ObjectNode
import java.time.Instant

interface WebhookOperationRepository {
    suspend fun findByActorIdAndIdempotencyKey(actorId: Long, key: String): WebhookOperation?

    suspend fun clearSecret(actorId: Long, key: String)

    suspend fun clearExpiredSecrets(cutoff: Instant)

    suspend fun save(actorId: Long, key: String, requestHash: String, response: ObjectNode, secretCiphertext: String?)
}
