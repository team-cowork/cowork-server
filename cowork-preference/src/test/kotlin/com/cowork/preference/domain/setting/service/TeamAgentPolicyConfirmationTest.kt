package com.cowork.preference.domain.setting.service

import com.cowork.preference.domain.access.exception.ProjectionNotReadyException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds

class TeamAgentPolicyConfirmationTest {

    private val version = Instant.parse("2026-12-02T00:00:00.123456Z")
    private val previous = version.minusNanos(1_000)
    private val newer = version.plusNanos(1_000)

    @Test
    fun `세 서비스가 버전에 도달했거나 더 최신이면 성공한다`() = runBlocking {
        var attempts = 0
        val confirmation = TeamAgentPolicyConfirmation(
            appliedVersions = { teamId ->
                assertEquals(42L, teamId)
                attempts++
                mapOf("team" to version, "channel" to newer, "chat" to if (attempts == 1) previous else version)
            },
        )

        confirmation.awaitApplied(42L, version)

        assertEquals(2, attempts)
    }

    @Test
    fun `서비스 하나라도 확인을 보내지 않으면 503으로 종료한다`() {
        for (missing in agentPolicyConsumers) {
            val confirmation = TeamAgentPolicyConfirmation(
                { (agentPolicyConsumers - missing).associateWith { newer } },
                timeout = 25.milliseconds,
            )

            assertThrows<ProjectionNotReadyException> { runBlocking { confirmation.awaitApplied(42L, version) } }
        }
    }
}
