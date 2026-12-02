package com.cowork.channel.global.consumer

import com.cowork.channel.global.policy.TeamAgentAccess
import com.cowork.channel.global.projection.ProjectionRecordProcessor
import com.cowork.channel.global.projection.ProjectionStreams
import com.cowork.channel.global.projection.toProjectionPrecision
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

@Component
class TeamAgentAccessConsumer(
    private val objectMapper: ObjectMapper,
    private val teamAgentAccess: TeamAgentAccess,
    private val teamAgentPolicyAckPublisher: TeamAgentPolicyAckPublisher,
    private val projectionRecordProcessor: ProjectionRecordProcessor,
    private val projectionStreams: ProjectionStreams,
) {
    @KafkaListener(
        topics = [Topics.PREFERENCE_TEAM_SETTING_STATE],
        groupId = "cowork-channel.team-setting-projection",
        containerFactory = "teamSettingListenerContainerFactory",
    )
    fun consume(record: ConsumerRecord<String, String>) {
        val stream = projectionStreams.teamSetting
        if (projectionRecordProcessor.processControlRecord(stream, record)) return

        val event = runCatching {
            val node = objectMapper.readTree(record.value())
            val teamIdNode = node.path("teamId")
            val allowed = node.path("agentAccessAllowed")
            require(node.path("schemaVersion").isIntegralNumber && node.path("schemaVersion").asInt() == 1)
            require(node.path("eventType").asString() == "UPSERT")
            require(teamIdNode.isIntegralNumber && teamIdNode.canConvertToLong())
            require(allowed.isMissingNode || allowed.isBoolean)
            val teamId = teamIdNode.asLong()
            require(teamId > 0 && record.key() == teamId.toString())
            val occurredAt = Instant.parse(node.path("occurredAt").asString()).toProjectionPrecision()
            val attemptId = node.path("agentPolicyAttemptId").takeUnless { it.isMissingNode }?.let {
                require(it.isString)
                UUID.fromString(it.asString()).also { id ->
                    require(id.version() == 4 && id.toString() == it.asString())
                }
            }
            val expiresAt = node.path("agentPolicyAttemptExpiresAt").takeUnless { it.isMissingNode }?.let {
                require(it.isString)
                Instant.parse(it.asString())
            }
            require((attemptId == null) == (expiresAt == null) && (attemptId == null || allowed.isBoolean))
            AgentAccessEvent(teamId, allowed.takeIf { it.isBoolean }?.asBoolean(), occurredAt, attemptId, expiresAt)
        }.getOrElse {
            projectionRecordProcessor.quarantineRecord(stream, record, "Invalid team setting state: ${it.message}")
            return
        }

        projectionRecordProcessor.applyRecord(stream, record) {
            event.allowed?.let { teamAgentAccess.apply(event.teamId, it, event.occurredAt) }
            if (event.attemptId != null && event.expiresAt != null) {
                teamAgentPolicyAckPublisher.stageAppliedAttempt(
                    event.teamId,
                    event.attemptId,
                    LocalDateTime.ofInstant(event.occurredAt, ZoneOffset.UTC),
                    event.expiresAt,
                )
            }
        }
    }

    private data class AgentAccessEvent(
        val teamId: Long,
        val allowed: Boolean?,
        val occurredAt: Instant,
        val attemptId: UUID?,
        val expiresAt: Instant?,
    )
}
