package com.cowork.preference.domain.setting.service

import com.cowork.preference.domain.access.exception.ProjectionNotReadyException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

class TeamAgentPolicyConfirmationTest {

    private val version = Instant.parse("2026-12-02T00:00:00.123456Z")
    private val attemptId = UUID.randomUUID()
    private val previous = version.minusNanos(1_000)
    private val newer = version.plusNanos(1_000)

    @Test
    fun `세 서비스가 현재 요청의 저장 버전을 확인하면 성공한다`() = runBlocking {
        var attempts = 0
        val confirmation = TeamAgentPolicyConfirmation(
            appliedVersions = { teamId, attempt ->
                assertEquals(42L, teamId)
                assertEquals(attemptId, attempt)
                attempts++
                mapOf("team" to version, "channel" to version, "chat" to if (attempts == 1) previous else version)
            },
        )

        confirmation.awaitApplied(42L, attemptId, version)

        assertEquals(2, attempts)
    }

    @Test
    fun `과거 요청의 확인과 더 최신 버전으로는 현재 요청을 확인하지 않는다`() {
        val previousAttempt = UUID.randomUUID()
        val stored = mapOf(
            previousAttempt to agentPolicyConsumers.associateWith { version },
            attemptId to agentPolicyConsumers.associateWith { newer },
        )
        val confirmation = TeamAgentPolicyConfirmation(
            { _, attempt -> stored[attempt].orEmpty() },
            timeout = 25.milliseconds,
        )

        assertThrows<ProjectionNotReadyException> { runBlocking { confirmation.awaitApplied(42L, attemptId, version) } }
    }

    @Test
    fun `서비스 하나라도 확인을 보내지 않으면 503으로 종료한다`() {
        for (missing in agentPolicyConsumers) {
            val confirmation = TeamAgentPolicyConfirmation(
                { _, _ -> (agentPolicyConsumers - missing).associateWith { version } },
                timeout = 25.milliseconds,
            )

            assertThrows<ProjectionNotReadyException> {
                runBlocking { confirmation.awaitApplied(42L, attemptId, version) }
            }
        }
    }
}
