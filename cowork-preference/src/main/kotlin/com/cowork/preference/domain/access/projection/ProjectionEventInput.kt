package com.cowork.preference.domain.access.projection

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

internal object ProjectionEventInput {
    fun positiveLong(payload: ObjectNode, field: String): Long {
        val value = payload.path(field)
        require(value.isIntegralNumber && value.canConvertToLong()) { "$field must be an integer" }
        val parsed = value.longValue()
        require(parsed > 0) { "$field must be positive" }
        return parsed
    }

    fun optionalPositiveLong(payload: ObjectNode, field: String): Long? =
        if (payload.hasNonNull(field)) positiveLong(payload, field) else null

    fun optionalObject(payload: ObjectNode, field: String): ObjectNode? =
        payload.get(field)?.takeUnless { it.isNull }?.asObject()

    fun occurredAt(payload: ObjectNode): Instant {
        val occurredAtValue = payload.path("occurredAt").stringValue(null)
            ?: error("occurredAt must be an RFC3339 string")
        return runCatching { Instant.parse(occurredAtValue) }
            .getOrElse { error("occurredAt must be an RFC3339 instant") }
    }
}
