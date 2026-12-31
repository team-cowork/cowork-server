package com.cowork.preference.domain.setting.event

import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.global.json.integerOrNull
import com.cowork.preference.global.json.orNull
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.messaging.command.CommandConsumer
import com.cowork.preference.global.messaging.command.model.CommandDecision
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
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
        val teamId = requireNotNull(payload["teamId"].integerOrNull()) { "teamId must be an integer" }
        require(teamId > 0 && key == teamId.toString()) { "teamId does not match the record key" }
        val version = Instant.parse(payload["version"].stringOrNull())
        require(version > Instant.EPOCH && version.nano % 1000 == 0) { "invalid policy version" }
        val attemptId = parseUuid(requireNotNull(payload["attemptId"].stringOrNull()) { "attemptId is required" })
        val generation = payload["datasetGeneration"].orNull()?.let {
            parseUuid(requireNotNull(it.stringOrNull()) { "datasetGeneration must be a string" })
        }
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
