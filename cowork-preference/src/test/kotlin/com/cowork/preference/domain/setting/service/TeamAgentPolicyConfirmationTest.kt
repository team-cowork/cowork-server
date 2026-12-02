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

    @Test
    fun `현재 팀 요청의 저장 버전에 대한 성공 판정을 기다린다`() = runBlocking {
        var attempts = 0
        val confirmation = TeamAgentPolicyConfirmation({ teamId, attempt, expectedVersion ->
            assertEquals(42L, teamId)
            assertEquals(attemptId, attempt)
            assertEquals(version, expectedVersion)
            ++attempts == 2
        })

        confirmation.awaitApplied(42L, attemptId, version)

        assertEquals(2, attempts)
    }

    @Test
    fun `폐기된 세대의 지연된 확인으로는 성공하지 않고 새 세대에서 같은 버전을 확인한다`() {
        val retiredGeneration = UUID.randomUUID()
        val replayedGeneration = UUID.randomUUID()
        var chatEvidence = retiredGeneration
        val confirmation = TeamAgentPolicyConfirmation(
            { _, _, _ -> chatEvidence != retiredGeneration },
            timeout = 25.milliseconds,
        )

        assertThrows<ProjectionNotReadyException> { runBlocking { confirmation.awaitApplied(42L, attemptId, version) } }
        chatEvidence = replayedGeneration
        runBlocking { confirmation.awaitApplied(42L, attemptId, version) }
    }

    @Test
    fun `성공 판정을 확정한 뒤 같은 세대를 폐기할 수 있다`() {
        var retired = false
        val confirmation = TeamAgentPolicyConfirmation({ _, _, _ -> !retired }, timeout = 25.milliseconds)

        runBlocking { confirmation.awaitApplied(42L, attemptId, version) }
        retired = true

        assertThrows<ProjectionNotReadyException> { runBlocking { confirmation.awaitApplied(42L, attemptId, version) } }
    }
}
