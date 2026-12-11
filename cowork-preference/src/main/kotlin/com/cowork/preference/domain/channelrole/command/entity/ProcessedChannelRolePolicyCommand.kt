package com.cowork.preference.domain.channelrole.command.entity

import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommandType
import tools.jackson.databind.node.ObjectNode

data class ProcessedChannelRolePolicyCommand(
    val operationId: String,
    val actorId: Long,
    val idempotencyKey: String,
    val requestHash: String,
    val commandType: ChannelRolePolicyCommandType,
    val teamId: Long,
    val channelId: Long,
    val roleId: Long,
    val actorMembershipVersion: String,
    val permissions: ObjectNode?,
    val result: ObjectNode,
)
