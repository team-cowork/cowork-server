package com.cowork.preference.domain.access.projection

import com.cowork.preference.global.json.integerOrNull
import com.cowork.preference.global.json.isNullOrMissing
import com.cowork.preference.global.json.orNull
import com.cowork.preference.global.json.stringOrNull
import kotlinx.serialization.json.JsonObject
import java.time.Instant

internal object ProjectionEventInput {
    fun positiveLong(payload: JsonObject, field: String): Long {
        val parsed = requireNotNull(payload[field].integerOrNull()) { "$field must be an integer" }
        require(parsed > 0) { "$field must be positive" }
        return parsed
    }

    fun optionalPositiveLong(payload: JsonObject, field: String): Long? =
        if (payload[field].isNullOrMissing) null else positiveLong(payload, field)

    fun optionalObject(payload: JsonObject, field: String): JsonObject? =
        payload[field].orNull()?.let { it as? JsonObject ?: error("$field must be an object") }

    fun occurredAt(payload: JsonObject): Instant {
        val occurredAtValue = payload["occurredAt"].stringOrNull()
            ?: error("occurredAt must be an RFC3339 string")
        return runCatching { Instant.parse(occurredAtValue) }
            .getOrElse { error("occurredAt must be an RFC3339 instant") }
    }
}
