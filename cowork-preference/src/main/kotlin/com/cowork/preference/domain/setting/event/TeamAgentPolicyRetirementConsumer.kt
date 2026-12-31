package com.cowork.preference.domain.setting.event

import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.messaging.command.CommandConsumer
import com.cowork.preference.global.messaging.command.model.CommandDecision
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vaxcer.core.Component
import java.time.Instant
import java.util.UUID

@Component
internal class TeamAgentPolicyRetirementConsumer(
    private val teamAgentPolicyAckRepository: TeamAgentPolicyAckRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : CommandConsumer<UUID, Nothing>(
    "cowork-preference.agent-policy-generation-retirement",
    "chat.agent-policy-generation-retirement.command.v1",
    "Chat policy generation retirement",
) {
    override fun parse(key: String?, value: String?): CommandDecision<UUID, Nothing> = runCatching {
        val generation = readJsonObject(requireNotNull(value))["datasetGeneration"].stringOrNull()
        require(generation != null && generation == key)
        UUID.fromString(generation).also { require(it.version() == 4 && it.toString() == generation) }
    }.fold(
        onSuccess = { CommandDecision.Apply(it) },
        onFailure = { CommandDecision.Quarantine(it.message ?: "Invalid retired Chat policy generation") },
    )

    override suspend fun applyCommand(command: UUID) {
        preferenceTransactionManager.write {
            teamAgentPolicyAckRepository.retireChatGeneration(command)
            preferenceOutboxRepository.enqueue(
                PreferenceEvent(
                    topic = "preference.agent-policy-generation-retirement.result.v1",
                    key = command.toString(),
                    payload = buildJsonObject { put("datasetGeneration", command.toString()) },
                    occurredAt = Instant.now(),
                ),
            )
        }
    }

    override suspend fun rejectInvalid(envelope: Nothing, record: CommandQuarantineRecord, reason: String) = Unit

    override suspend fun quarantine(record: CommandQuarantineRecord) = teamAgentPolicyAckRepository.quarantine(record)
}
