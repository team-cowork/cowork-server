package com.cowork.preference.domain.setting.command.entity

import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommandType
import tools.jackson.databind.node.ObjectNode

data class ProcessedGithubRepoSettingCommand(
    val operationId: String,
    val idempotencyKey: String,
    val commandType: GithubRepoSettingCommandType,
    val repoId: Long,
    val requestedBy: Long?,
    val labelAutoApply: Boolean?,
    val commandOccurredAt: String,
    val result: ObjectNode?,
)
