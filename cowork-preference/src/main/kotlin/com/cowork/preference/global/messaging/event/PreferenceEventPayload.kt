package com.cowork.preference.global.messaging.event

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

internal object PreferenceEventPayload {
    fun basePayload(eventType: String, occurredAt: Instant, fields: JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject {
            put("eventType", eventType)
            put("occurredAt", occurredAt.toString())
            fields()
        }
}
