package com.cowork.preference.domain.channelrole.model

import com.cowork.preference.global.json.booleanOrNull
import kotlinx.serialization.json.JsonObject
import java.time.Instant

data class ChannelRolePolicyState(
    val teamId: Long,
    val channelId: Long,
    val roleId: Long,
    val permissions: JsonObject?,
    val stateOccurredAt: Instant,
) {
    // A value that is not a boolean is not an overwrite. (Claude, 2026-12-31T04:08:43Z)
    fun overwrites(): Map<String, Boolean> =
        permissions.orEmpty().mapNotNull { (key, value) -> value.booleanOrNull()?.let { key to it } }.toMap()
}
