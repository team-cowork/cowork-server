package com.cowork.preference.domain.channelrole.model

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

data class ChannelRolePolicyState(
    val teamId: Long,
    val channelId: Long,
    val roleId: Long,
    val permissions: ObjectNode?,
    val stateOccurredAt: Instant,
)
