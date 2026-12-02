package com.cowork.channel.global.consumer

import com.cowork.channel.global.outbox.OutboxWriter
import com.cowork.channel.global.projection.ProjectionReadinessState
import com.cowork.channel.global.projection.ProjectionStreams
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

@Component
class TeamAgentPolicyAckPublisher(
    private val jdbcTemplate: JdbcTemplate,
    private val outboxWriter: OutboxWriter,
    private val projectionReadinessState: ProjectionReadinessState,
    private val projectionStreams: ProjectionStreams,
) {
    @Transactional(propagation = Propagation.MANDATORY)
    fun stageAppliedAttempt(teamId: Long, attemptId: UUID, version: LocalDateTime, expiresAt: Instant) {
        // The version-aware state upsert holds the row lock. A stale write cannot stage its attempt.
        jdbcTemplate.update(
            """
            INSERT INTO tb_team_agent_policy_attempts (attempt_id, team_id, policy_version, expires_at)
            SELECT ?, team_id, source_occurred_at, ? FROM tb_team_agent_access_projections
            WHERE team_id = ? AND source_occurred_at = ? AND ? > UTC_TIMESTAMP(6)
            ON DUPLICATE KEY UPDATE attempt_id = tb_team_agent_policy_attempts.attempt_id
            """.trimIndent(),
            attemptId.toString(),
            LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC),
            teamId,
            version,
            LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC),
        )
    }

    @Scheduled(fixedDelay = 500)
    @Transactional
    fun enqueueAppliedVersions() {
        jdbcTemplate.update("DELETE FROM tb_team_agent_policy_attempts WHERE expires_at <= UTC_TIMESTAMP(6)")
        if (!projectionReadinessState.isCaughtUp(setOf(projectionStreams.teamSetting))) return

        val pending = jdbcTemplate.query(
            """
            SELECT attempt_id, p.team_id, policy_version FROM tb_team_agent_policy_attempts p
            JOIN tb_team_agent_access_projections s ON s.team_id = p.team_id AND s.source_occurred_at >= policy_version
            WHERE expires_at > UTC_TIMESTAMP(6)
            ORDER BY expires_at, attempt_id
            LIMIT 100 FOR UPDATE OF p SKIP LOCKED
            """.trimIndent(),
        ) { row, _ ->
            PendingAttempt(
                row.getString("attempt_id"),
                row.getLong("team_id"),
                row.getObject("policy_version", LocalDateTime::class.java),
            )
        }
        for (attempt in pending) {
            outboxWriter.enqueue(
                "channel.agent-policy-applied.event.v1",
                attempt.teamId.toString(),
                mapOf(
                    "teamId" to attempt.teamId,
                    "version" to attempt.version.toInstant(ZoneOffset.UTC).toString(),
                    "attemptId" to attempt.id,
                ),
            )
            jdbcTemplate.update("DELETE FROM tb_team_agent_policy_attempts WHERE attempt_id = ?", attempt.id)
        }
    }

    private data class PendingAttempt(val id: String, val teamId: Long, val version: LocalDateTime)
}
