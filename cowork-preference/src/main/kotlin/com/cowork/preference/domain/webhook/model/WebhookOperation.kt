package com.cowork.preference.domain.webhook.model

import kotlinx.serialization.json.JsonObject
import java.time.Instant

data class WebhookOperation(
    val actorId: Long,
    val idempotencyKey: String,
    val requestHash: String,
    val response: JsonObject,
    val secretCiphertext: String?,
    val createdAt: Instant,
)
