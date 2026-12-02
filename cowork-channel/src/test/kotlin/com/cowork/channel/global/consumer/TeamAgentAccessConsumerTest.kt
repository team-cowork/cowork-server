package com.cowork.channel.global.consumer

import com.cowork.channel.global.policy.TeamAgentAccess
import com.cowork.channel.global.projection.ProjectionRecordProcessor
import com.cowork.channel.global.projection.ProjectionStreams
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

class TeamAgentAccessConsumerTest {

    private val mapper = JsonMapper.builder().build()
    private val access = mockk<TeamAgentAccess>(relaxed = true)
    private val processor = mockk<ProjectionRecordProcessor>()
    private val streams = ProjectionStreams()
    private val ackPublisher = mockk<TeamAgentPolicyAckPublisher>(relaxed = true)
    private val consumer = TeamAgentAccessConsumer(mapper, access, ackPublisher, processor, streams)
    private val version = Instant.parse("2026-12-02T00:00:00.123456Z")

    @BeforeEach
    fun setUp() {
        every { processor.processControlRecord(streams.teamSetting, any()) } returns false
        every { processor.applyRecord(streams.teamSetting, any(), any()) } answers { thirdArg<() -> Unit>()() }
    }

    @Test
    fun `채널 투영에 정책 값과 버전을 전달함`() {
        consumer.consume(record(agentAccessAllowed = false))

        verify { access.apply(42L, false, version) }
    }

    @Test
    fun `정책 필드가 없는 과거 이벤트로 정책을 확인하지 않음`() {
        consumer.consume(record(agentAccessAllowed = null))

        verify(exactly = 0) { access.apply(any(), any(), any()) }
        verify(exactly = 0) { ackPublisher.stageAppliedAttempt(any(), any(), any(), any()) }
    }

    private fun record(agentAccessAllowed: Boolean?): ConsumerRecord<String, String> {
        val payload = mapper.createObjectNode()
            .put("schemaVersion", 1)
            .put("eventType", "UPSERT")
            .put("teamId", 42)
            .put("occurredAt", version.toString())
        agentAccessAllowed?.let { payload.put("agentAccessAllowed", it) }
        return ConsumerRecord(Topics.PREFERENCE_TEAM_SETTING_STATE, 0, 8L, "42", payload.toString())
    }
}
