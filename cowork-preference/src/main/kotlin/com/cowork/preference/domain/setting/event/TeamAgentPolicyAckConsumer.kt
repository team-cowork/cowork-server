package com.cowork.preference.domain.setting.event

import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.global.messaging.command.CommandConsumer
import com.cowork.preference.global.messaging.command.model.CommandDecision
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import io.vertx.core.Vertx
import io.vertx.core.json.JsonObject
import kotlinx.coroutines.CoroutineScope
import java.time.Instant

internal data class TeamAgentPolicyAck(val teamId: Long, val version: Instant)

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
        TeamAgentPolicyAck(teamId, version)
    }.fold(
        onSuccess = { CommandDecision.Apply(it) },
        onFailure = { CommandDecision.Quarantine(it.message ?: "invalid agent policy acknowledgment") },
    )

    override suspend fun applyCommand(command: TeamAgentPolicyAck) =
        teamAgentPolicyAckRepository.record(consumerService, command.teamId, command.version)

    override suspend fun rejectInvalid(envelope: Nothing, record: CommandQuarantineRecord, reason: String) = Unit

    override suspend fun quarantine(record: CommandQuarantineRecord) = teamAgentPolicyAckRepository.quarantine(record)
}
