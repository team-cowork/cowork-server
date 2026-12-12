package com.cowork.preference.domain.setting.event

import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.command.CommandConsumer
import com.cowork.preference.global.messaging.command.model.CommandDecision
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.util.UUID

internal data class TeamAgentPolicyAck(
    val teamId: Long,
    val version: Instant,
    val attemptId: UUID,
    val datasetGeneration: UUID?,
)

internal class TeamAgentPolicyAckConsumer(
    private val consumerService: String,
    private val teamAgentPolicyAckRepository: TeamAgentPolicyAckRepository,
) : CommandConsumer<TeamAgentPolicyAck, Nothing>(
    "cowork-preference.$consumerService-agent-policy-applied",
    "$consumerService.agent-policy-applied.event.v1",
    "agent policy acknowledgment",
) {
    override fun parse(key: String?, value: String?): CommandDecision<TeamAgentPolicyAck, Nothing> = runCatching {
        val payload = readJsonObject(requireNotNull(value))
        val id = payload.get("teamId")
        require(id != null && (id.isInt || id.isLong)) { "teamId must be an integer" }
        val teamId = id.longValue()
        require(teamId > 0 && key == teamId.toString()) { "teamId does not match the record key" }
        val version = Instant.parse(payload.get("version")?.stringValue(null))
        require(version > Instant.EPOCH && version.nano % 1000 == 0) { "invalid policy version" }
        val attemptId =
            parseUuid(requireNotNull(payload.get("attemptId")?.stringValue(null)) { "attemptId is required" })
        val generation = payload.get("datasetGeneration")?.takeUnless { it.isNull }?.stringValue()?.let(::parseUuid)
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
