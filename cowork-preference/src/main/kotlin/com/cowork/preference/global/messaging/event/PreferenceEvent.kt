package com.cowork.preference.global.messaging.event

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

data class PreferenceEvent(
    val topic: String,
    val key: String,
    val payload: ObjectNode,
    val occurredAt: Instant,
    val partition: Int? = null,
)
