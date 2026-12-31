package com.cowork.preference.domain.setting.command.repository.impl

import com.cowork.preference.domain.setting.command.entity.ProcessedGithubRepoSettingCommand
import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommand
import com.cowork.preference.domain.setting.command.repository.GithubRepoSettingCommandInboxRepository
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.command.model.ProcessedCommandMatches
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient

@Repository
internal class GithubRepoSettingCommandInboxRepositoryImpl(private val databaseClient: DatabaseClient) :
    GithubRepoSettingCommandInboxRepository {
    private val commands = databaseClient.table(
        "tb_github_repo_setting_command_inbox",
        ProcessedGithubRepoSettingCommand::operationId,
    ) {
        json(ProcessedGithubRepoSettingCommand::result, JsonObject::toString, ::readJsonObject)
    }

    override suspend fun findMatches(
        command: GithubRepoSettingCommand,
    ): ProcessedCommandMatches<ProcessedGithubRepoSettingCommand> {
        val processed = commands.find {
            anyOf {
                where(ProcessedGithubRepoSettingCommand::operationId, command.operationId)
                allOf {
                    where(ProcessedGithubRepoSettingCommand::requestedBy, command.requestedBy)
                    where(ProcessedGithubRepoSettingCommand::idempotencyKey, command.idempotencyKey)
                }
            }
            forUpdate()
        }.toList()
        return ProcessedCommandMatches(
            byOperationId = processed.firstOrNull { it.operationId == command.operationId },
            byIdempotencyKey = processed.firstOrNull {
                it.requestedBy == command.requestedBy && it.idempotencyKey == command.idempotencyKey
            },
        )
    }

    override suspend fun insert(command: GithubRepoSettingCommand, result: JsonObject?) {
        commands.insert(
            ProcessedGithubRepoSettingCommand(
                operationId = command.operationId,
                idempotencyKey = command.idempotencyKey,
                commandType = command.commandType,
                repoId = command.repoId,
                requestedBy = command.requestedBy,
                labelAutoApply = command.labelAutoApply,
                commandOccurredAt = command.occurredAt.toString(),
                result = result,
            ),
        )
    }

    override suspend fun quarantine(record: CommandQuarantineRecord): Boolean {
        val result = databaseClient.sql(
            """
            INSERT INTO tb_github_repo_setting_command_quarantine
                (topic, partition_id, record_offset, record_key, payload, reason)
            VALUES ($1, $2, $3, $4, $5, $6)
            ON CONFLICT (topic, partition_id, record_offset) DO NOTHING
            """.trimIndent(),
        )
            .bind(0, record.topic)
            .bind(1, record.partition)
            .bind(2, record.offset)
            .bindNullable(3, record.key)
            .bindNullable(4, record.payload)
            .bind(5, record.reason)
            .execute()
        return result == 1L
    }
}
