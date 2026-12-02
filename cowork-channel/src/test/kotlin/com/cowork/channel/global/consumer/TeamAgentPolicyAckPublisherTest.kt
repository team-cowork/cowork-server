package com.cowork.channel.global.consumer

import com.cowork.channel.global.outbox.OutboxWriter
import com.cowork.channel.global.projection.ProjectionReadinessState
import com.cowork.channel.global.projection.ProjectionStreams
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

class TeamAgentPolicyAckPublisherTest {

    private val jdbcTemplate = mockk<JdbcTemplate>()
    private val outboxWriter = mockk<OutboxWriter>(relaxed = true)
    private val readiness = mockk<ProjectionReadinessState>()
    private val streams = ProjectionStreams()
    private val publisher = TeamAgentPolicyAckPublisher(jdbcTemplate, outboxWriter, readiness, streams)

    @Test
    fun `투영이 준비된 뒤에만 적용된 버전을 확인함`() {
        val version = Instant.parse("2026-12-02T00:00:00.123456Z")
        every { readiness.isCaughtUp(setOf(streams.teamSetting)) } returnsMany listOf(false, true)
        every { jdbcTemplate.query(any<String>(), any<RowMapper<Pair<Long, LocalDateTime>>>()) } returns
            listOf(42L to LocalDateTime.ofInstant(version, ZoneOffset.UTC))
        every { jdbcTemplate.update(any<String>(), 42L) } returns 1

        publisher.enqueueAppliedVersions()
        verify(exactly = 0) { outboxWriter.enqueue(any(), any(), any()) }

        publisher.enqueueAppliedVersions()
        verify(exactly = 1) {
            outboxWriter.enqueue(
                "channel.agent-policy-applied.event.v1",
                "42",
                mapOf("teamId" to 42L, "version" to version.toString()),
            )
        }
        verify(exactly = 1) { jdbcTemplate.update(any<String>(), 42L) }
    }
}
