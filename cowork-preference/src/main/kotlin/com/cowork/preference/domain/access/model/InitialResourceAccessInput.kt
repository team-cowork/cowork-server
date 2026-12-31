package com.cowork.preference.domain.access.model

import com.cowork.preference.global.json.integerOrNull
import com.cowork.preference.global.json.stringOrNull
import kotlinx.serialization.json.JsonObject
import java.time.Instant

internal object InitialResourceAccessInput {
    fun authorizationVersion(payload: JsonObject, name: String, membershipVersion: Instant): Instant {
        val text = payload[name].stringOrNull() ?: error("$name must be an RFC3339 string")
        val version = Instant.parse(text)
        require(version > Instant.EPOCH && version <= membershipVersion) { "$name is outside the membership version" }
        return version
    }

    fun positiveId(payload: JsonObject, name: String): Long {
        val value = payload[name].integerOrNull()
        require(value != null && value > 0) { "$name must be a positive integer" }
        return value
    }
}
