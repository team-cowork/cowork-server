package com.cowork.preference.domain.teamrole.command.repository.impl

import com.cowork.preference.domain.teamrole.command.entity.ProcessedTeamRoleCommand
import com.cowork.preference.domain.teamrole.command.model.TeamRoleCommand
import com.cowork.preference.domain.teamrole.command.repository.TeamRoleCommandInboxRepository
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.command.model.ProcessedCommandMatches
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient

@Repository
internal class TeamRoleCommandInboxRepositoryImpl(private val databaseClient: DatabaseClient) :
    TeamRoleCommandInboxRepository {
    private val commands = databaseClient.table("tb_team_role_command_inbox", ProcessedTeamRoleCommand::operationId) {
        json(ProcessedTeamRoleCommand::result, JsonObject::toString, ::readJsonObject)
    }

    override suspend fun findMatches(command: TeamRoleCommand): ProcessedCommandMatches<ProcessedTeamRoleCommand> {
        val processed = commands.find {
            anyOf {
                where(ProcessedTeamRoleCommand::operationId, command.operationId)
                allOf {
                    where(ProcessedTeamRoleCommand::actorId, command.actorId)
                    where(ProcessedTeamRoleCommand::idempotencyKey, command.idempotencyKey)
                }
            }
            forUpdate()
        }.toList()
        return ProcessedCommandMatches(
            byOperationId = processed.firstOrNull { it.operationId == command.operationId },
            byIdempotencyKey = processed.firstOrNull {
                it.actorId == command.actorId && it.idempotencyKey == command.idempotencyKey
            },
        )
    }

    override suspend fun insert(command: TeamRoleCommand, result: JsonObject) {
        commands.insert(
            ProcessedTeamRoleCommand(
                operationId = command.operationId,
                actorId = command.actorId,
                idempotencyKey = command.idempotencyKey,
                requestHash = command.requestHash,
                commandType = command.commandType.name,
                teamId = command.teamId,
                result = result,
            ),
        )
    }

    override suspend fun quarantine(record: CommandQuarantineRecord): Boolean {
        val result = databaseClient.sql(
            """
            INSERT INTO tb_team_role_command_quarantine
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
