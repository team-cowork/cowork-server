package com.cowork.preference.domain.channelrole.command.entity

import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommandType
import kotlinx.serialization.json.JsonObject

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
    val permissions: JsonObject?,
    val result: JsonObject,
)
