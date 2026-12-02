package com.cowork.preference.domain.setting.service

import com.cowork.preference.domain.access.exception.ProjectionNotReadyException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal val agentPolicyConsumers = setOf("team", "channel", "chat")

internal class TeamAgentPolicyConfirmation(
    private val appliedVersions: suspend (Long, UUID) -> Map<String, Instant>,
    private val timeout: Duration = 5.seconds,
) {
    suspend fun awaitApplied(teamId: Long, attemptId: UUID, version: Instant) {
        val confirmed = withTimeoutOrNull(timeout) {
            while (!hasApplied(teamId, attemptId, version)) delay(100.milliseconds)
            true
        }
        if (confirmed == null) {
            throw ProjectionNotReadyException("팀 에이전트 정책을 저장했습니다. 적용을 확인하려면 같은 값으로 다시 요청하십시오.")
        }
    }

    private suspend fun hasApplied(teamId: Long, attemptId: UUID, version: Instant): Boolean {
        val versions = appliedVersions(teamId, attemptId)
        return agentPolicyConsumers.all { consumer -> versions[consumer] == version }
    }
}
