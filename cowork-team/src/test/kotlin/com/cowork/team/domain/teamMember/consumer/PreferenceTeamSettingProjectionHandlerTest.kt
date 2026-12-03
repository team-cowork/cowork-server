package com.cowork.team.domain.teamMember.consumer

import io.kotest.core.spec.style.DescribeSpec
import io.mockk.mockk
import io.mockk.verifyOrder
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

class PreferenceTeamSettingProjectionHandlerTest :
    DescribeSpec({
        it("정책과 닉네임을 원자적으로 버전 비교한 뒤 같은 버전의 확인을 요청한다") {
            val jdbcTemplate = mockk<JdbcTemplate>(relaxed = true)
            val publisher = mockk<TeamAgentPolicyAckPublisher>(relaxed = true)
            val handler = PreferenceTeamSettingProjectionHandler(jdbcTemplate, publisher)
            val version = Instant.parse("2026-12-02T00:00:00.123456Z")
            val expires = version.plusSeconds(60)
            val occurred = LocalDateTime.ofInstant(version, ZoneOffset.UTC)
            val attemptId = UUID.randomUUID()

            handler.handle(
                PreferenceTeamSettingEvent(
                    eventType = "UPSERT",
                    teamId = 42L,
                    occurredAt = version,
                    nicknameFormatEnforced = true,
                    nicknameFormatExample = " ",
                    agentAccessAllowed = false,
                    agentPolicyAttemptId = attemptId,
                    agentPolicyAttemptExpiresAt = expires,
                ),
            )

            verifyOrder {
                jdbcTemplate.update(
                    match<String> { "ON DUPLICATE KEY UPDATE" in it && "GREATEST" in it },
                    42L,
                    false,
                    null,
                    occurred,
                    false,
                    false,
                )
                publisher.stageAppliedAttempt(42L, attemptId, occurred, expires)
            }
        }
    })
