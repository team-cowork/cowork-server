package com.cowork.preference.domain.webhook.model

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class NewWebhook(val name: String, val avatarUrl: String?, val isSecure: Boolean, val isActive: Boolean) {
    // Stored request hashes cover this text. They used uppercase hex in control character escapes, but kotlinx writes
    // lowercase, so restore it to keep retries of earlier requests replayable. (Claude, 2026-12-31T03:57:54Z)
    fun idempotencyPayload(): String = buildJsonObject {
        put("name", name)
        put("avatarUrl", avatarUrl)
        put("isSecure", isSecure)
        put("isActive", isActive)
    }.toString().replace(JSON_ESCAPE) { match ->
        val escape = match.groupValues[1]
        if (escape.length == 1) match.value else "\\u${escape.drop(1).uppercase()}"
    }

    private companion object {
        // Consumes every escape pair so that an escaped backslash before a literal "u001b" stays unchanged.
        // (Claude, 2026-12-31T04:13:00Z)
        val JSON_ESCAPE = Regex("""\\(u[0-9a-f]{4}|.)""")
    }
}
