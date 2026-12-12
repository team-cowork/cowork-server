package com.cowork.preference.domain.teamrole.command.repository

import com.cowork.preference.domain.teamrole.command.entity.ProcessedTeamRoleCommand
import com.cowork.preference.domain.teamrole.command.model.TeamRoleCommand
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.command.model.ProcessedCommandMatches
import tools.jackson.databind.node.ObjectNode

interface TeamRoleCommandInboxRepository {
    suspend fun findMatches(command: TeamRoleCommand): ProcessedCommandMatches<ProcessedTeamRoleCommand>

    suspend fun insert(command: TeamRoleCommand, result: ObjectNode)

    suspend fun quarantine(record: CommandQuarantineRecord): Boolean
}
