package com.cowork.preference.domain.channelrole.command.repository.impl

import com.cowork.preference.domain.channelrole.command.entity.ProcessedChannelRolePolicyCommand
import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommand
import com.cowork.preference.domain.channelrole.command.repository.ChannelRolePolicyCommandInboxRepository
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.command.model.ProcessedCommandMatches
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient

@Repository
internal class ChannelRolePolicyCommandInboxRepositoryImpl(private val databaseClient: DatabaseClient) :
    ChannelRolePolicyCommandInboxRepository {
    private val commands = databaseClient.table(
        "tb_channel_role_policy_command_inbox",
        ProcessedChannelRolePolicyCommand::operationId,
    ) {
        json(ProcessedChannelRolePolicyCommand::result, JsonObject::toString, ::readJsonObject)
        json(ProcessedChannelRolePolicyCommand::permissions, JsonObject::toString, ::readJsonObject)
    }

    override suspend fun findMatches(
        command: ChannelRolePolicyCommand,
    ): ProcessedCommandMatches<ProcessedChannelRolePolicyCommand> {
        val processed = commands.find {
            anyOf {
                where(ProcessedChannelRolePolicyCommand::operationId, command.operationId)
                allOf {
                    where(ProcessedChannelRolePolicyCommand::actorId, command.actorId)
                    where(ProcessedChannelRolePolicyCommand::idempotencyKey, command.idempotencyKey)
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

    override suspend fun insert(command: ChannelRolePolicyCommand, result: JsonObject) {
        commands.insert(
            ProcessedChannelRolePolicyCommand(
                operationId = command.operationId,
                actorId = command.actorId,
                idempotencyKey = command.idempotencyKey,
                requestHash = command.requestHash,
                commandType = command.commandType,
                teamId = command.teamId,
                channelId = command.channelId,
                roleId = command.roleId,
                actorMembershipVersion = command.actorMembershipVersion.toString(),
                permissions = command.permissions,
                result = result,
            ),
        )
    }

    override suspend fun quarantine(record: CommandQuarantineRecord): Boolean {
        val result = databaseClient.sql(
            """
            INSERT INTO tb_channel_role_policy_command_quarantine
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
