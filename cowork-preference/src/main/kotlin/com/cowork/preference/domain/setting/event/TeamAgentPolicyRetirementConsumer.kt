package com.cowork.preference.domain.setting.event

import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.global.messaging.command.CommandConsumer
import com.cowork.preference.global.messaging.command.model.CommandDecision
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.outbox.PreferenceOutboxRepository
import io.vertx.core.Vertx
import io.vertx.core.json.JsonObject
import kotlinx.coroutines.CoroutineScope
import java.time.Instant
import java.util.UUID

internal class TeamAgentPolicyRetirementConsumer(
    vertx: Vertx,
    bootstrapServers: String,
    scope: CoroutineScope,
    private val teamAgentPolicyAckRepository: TeamAgentPolicyAckRepository,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : CommandConsumer<UUID, Nothing>(
    vertx,
    bootstrapServers,
    "cowork-preference.agent-policy-generation-retirement",
    "chat.agent-policy-generation-retirement.command.v1",
    "Chat policy generation retirement",
    "Chat policy generation retirement",
    scope,
) {
    override fun parse(key: String?, value: String?): CommandDecision<UUID, Nothing> = runCatching {
        val generation = JsonObject(requireNotNull(value)).getString("datasetGeneration")
        require(generation != null && generation == key)
        UUID.fromString(generation).also { require(it.version() == 4 && it.toString() == generation) }
    }.fold(
        onSuccess = { CommandDecision.Apply(it) },
        onFailure = { CommandDecision.Quarantine(it.message ?: "Invalid retired Chat policy generation") },
    )

    override suspend fun applyCommand(command: UUID) {
        preferenceOutboxRepository.inTransaction { client ->
            teamAgentPolicyAckRepository.retireChatGeneration(client, command)
            preferenceOutboxRepository.enqueue(
                client,
                PreferenceEvent(
                    topic = "preference.agent-policy-generation-retirement.result.v1",
                    key = command.toString(),
                    payload = JsonObject().put("datasetGeneration", command.toString()),
                    occurredAt = Instant.now(),
                ),
            )
        }
    }

    override suspend fun rejectInvalid(envelope: Nothing, record: CommandQuarantineRecord, reason: String) = Unit

    override suspend fun quarantine(record: CommandQuarantineRecord) = teamAgentPolicyAckRepository.quarantine(record)
}
