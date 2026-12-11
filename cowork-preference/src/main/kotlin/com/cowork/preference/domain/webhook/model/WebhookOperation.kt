package com.cowork.preference.domain.webhook.model

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

data class WebhookOperation(
    val requestHash: String,
    val response: ObjectNode,
    val secretCiphertext: String?,
    val createdAt: Instant,
)
