package com.cowork.preference.domain.channelrole.model

import kotlinx.serialization.json.JsonObject
import java.time.Instant

data class ChannelRolePolicyState(
    val teamId: Long,
    val channelId: Long,
    val roleId: Long,
    val permissions: JsonObject?,
    val stateOccurredAt: Instant,
)
