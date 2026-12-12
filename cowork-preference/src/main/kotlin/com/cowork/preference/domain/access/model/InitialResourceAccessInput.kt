package com.cowork.preference.domain.access.model

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

internal object InitialResourceAccessInput {
    fun authorizationVersion(payload: ObjectNode, name: String, membershipVersion: Instant): Instant {
        val text = payload.path(name).stringValue(null) ?: error("$name must be an RFC3339 string")
        val version = Instant.parse(text)
        require(version > Instant.EPOCH && version <= membershipVersion) { "$name is outside the membership version" }
        return version
    }

    fun positiveId(payload: ObjectNode, name: String): Long {
        val value = payload.path(name)
        require(value.isIntegralNumber && value.canConvertToLong() && value.longValue() > 0) {
            "$name must be a positive integer"
        }
        return value.longValue()
    }
}
