package com.cowork.preference.domain.setting.command.repository

import com.cowork.preference.domain.setting.command.entity.ProcessedGithubRepoSettingCommand
import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommand
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.command.model.ProcessedCommandMatches
import tools.jackson.databind.node.ObjectNode

interface GithubRepoSettingCommandInboxRepository {
    suspend fun findMatches(
        command: GithubRepoSettingCommand,
    ): ProcessedCommandMatches<ProcessedGithubRepoSettingCommand>

    suspend fun insert(command: GithubRepoSettingCommand, result: ObjectNode?)

    suspend fun quarantine(record: CommandQuarantineRecord): Boolean
}
