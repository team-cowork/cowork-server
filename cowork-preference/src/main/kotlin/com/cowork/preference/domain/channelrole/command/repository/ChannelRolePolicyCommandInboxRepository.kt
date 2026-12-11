package com.cowork.preference.domain.channelrole.command.repository

import com.cowork.preference.domain.channelrole.command.entity.ProcessedChannelRolePolicyCommand
import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommand
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.command.model.ProcessedCommandMatches
import tools.jackson.databind.node.ObjectNode

interface ChannelRolePolicyCommandInboxRepository {
    suspend fun findMatches(
        command: ChannelRolePolicyCommand,
    ): ProcessedCommandMatches<ProcessedChannelRolePolicyCommand>

    suspend fun insert(command: ChannelRolePolicyCommand, result: ObjectNode)

    suspend fun quarantine(record: CommandQuarantineRecord): Boolean
}
