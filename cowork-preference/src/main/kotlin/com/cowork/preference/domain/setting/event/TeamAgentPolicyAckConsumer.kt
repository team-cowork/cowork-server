package com.cowork.preference.domain.setting.event

import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.global.messaging.command.CommandConsumer
import com.cowork.preference.global.messaging.command.model.CommandDecision
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import io.vertx.core.Vertx
import io.vertx.core.json.JsonObject
import kotlinx.coroutines.CoroutineScope
import java.time.Instant
import java.util.UUID

internal data class TeamAgentPolicyAck(
    val teamId: Long,
    val version: Instant,
    val attemptId: UUID,
    val datasetGeneration: UUID?,
)

internal class TeamAgentPolicyAckConsumer(
    vertx: Vertx,
    bootstrapServers: String,
    private val consumerService: String,
    private val teamAgentPolicyAckRepository: TeamAgentPolicyAckRepository,
    scope: CoroutineScope,
) : CommandConsumer<TeamAgentPolicyAck, Nothing>(
    vertx,
    bootstrapServers,
    "cowork-preference.$consumerService-agent-policy-applied",
    "$consumerService.agent-policy-applied.event.v1",
    "Agent policy acknowledgment",
    "agent policy acknowledgment",
    scope,
) {
    override fun parse(key: String?, value: String?): CommandDecision<TeamAgentPolicyAck, Nothing> = runCatching {
        val payload = JsonObject(requireNotNull(value))
        val teamId = when (val id = payload.getValue("teamId")) {
            is Int -> id.toLong()
            is Long -> id
            else -> error("teamId must be an integer")
        }
        require(teamId > 0 && key == teamId.toString()) { "teamId does not match the record key" }
        val version = Instant.parse(payload.getString("version"))
        require(version > Instant.EPOCH && version.nano % 1000 == 0) { "invalid policy version" }
        val attemptId = parseUuid(requireNotNull(payload.getString("attemptId")) { "attemptId is required" })
        val generation = payload.getString("datasetGeneration")?.let(::parseUuid)
        require((consumerService == "chat") == (generation != null)) { "datasetGeneration is required only for chat" }
        TeamAgentPolicyAck(teamId, version, attemptId, generation)
    }.fold(
        onSuccess = { CommandDecision.Apply(it) },
        onFailure = { CommandDecision.Quarantine(it.message ?: "invalid agent policy acknowledgment") },
    )

    override suspend fun applyCommand(command: TeamAgentPolicyAck) {
        val generation = command.datasetGeneration
        if (generation != null) {
            teamAgentPolicyAckRepository.recordChat(command.teamId, command.attemptId, command.version, generation)
        } else {
            teamAgentPolicyAckRepository.record(consumerService, command.teamId, command.attemptId, command.version)
        }
    }

    private fun parseUuid(value: String): UUID =
        UUID.fromString(value).also { require(it.version() == 4 && it.toString() == value) { "invalid UUID" } }

    override suspend fun rejectInvalid(envelope: Nothing, record: CommandQuarantineRecord, reason: String) = Unit

    override suspend fun quarantine(record: CommandQuarantineRecord) = teamAgentPolicyAckRepository.quarantine(record)
}
