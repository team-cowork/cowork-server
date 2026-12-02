package com.cowork.team.domain.teamMember.consumer

import com.cowork.team.global.outbox.OutboxWriter
import com.cowork.team.global.projection.ProjectionReadinessState
import io.kotest.core.spec.style.DescribeSpec
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

class TeamAgentPolicyAckPublisherTest :
    DescribeSpec({
        val jdbcTemplate = mockk<JdbcTemplate>()
        val outboxWriter = mockk<OutboxWriter>(relaxed = true)
        val readiness = mockk<ProjectionReadinessState>()
        val publisher = TeamAgentPolicyAckPublisher(jdbcTemplate, outboxWriter, readiness)

        it("투영이 준비된 뒤에만 적용된 버전을 확인한다") {
            val version = Instant.parse("2026-12-02T00:00:00.123456Z")
            every { readiness.isReady() } returnsMany listOf(false, true)
            every { jdbcTemplate.query(any<String>(), any<RowMapper<Pair<Long, LocalDateTime>>>()) } returns
                listOf(42L to LocalDateTime.ofInstant(version, ZoneOffset.UTC))
            every { jdbcTemplate.update(any<String>(), 42L) } returns 1

            publisher.enqueueAppliedVersions()
            verify(exactly = 0) { outboxWriter.enqueue(any(), any(), any()) }

            publisher.enqueueAppliedVersions()
            verify(exactly = 1) {
                outboxWriter.enqueue(
                    "team.agent-policy-applied.event.v1",
                    "42",
                    mapOf("teamId" to 42L, "version" to version.toString()),
                )
            }
            verify(exactly = 1) { jdbcTemplate.update(any<String>(), 42L) }
        }
    })
