package com.cowork.preference.global.messaging.event

import com.cowork.preference.global.json.jsonMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Instant

internal object PreferenceEventPayload {
    fun basePayload(eventType: String, occurredAt: Instant): ObjectNode = jsonMapper.createObjectNode()
        .put("eventType", eventType)
        .put("occurredAt", occurredAt.toString())
}
