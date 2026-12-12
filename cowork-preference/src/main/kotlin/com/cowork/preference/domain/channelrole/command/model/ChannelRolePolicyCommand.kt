package com.cowork.preference.domain.channelrole.command.model

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

data class ChannelRolePolicyCommand(
    val operationId: String,
    val idempotencyKey: String,
    val requestHash: String,
    val commandType: ChannelRolePolicyCommandType,
    val teamId: Long,
    val channelId: Long,
    val roleId: Long,
    val actorId: Long,
    val actorMembershipVersion: Instant,
    val permissions: ObjectNode?,
    val submittedAt: Instant,
)
