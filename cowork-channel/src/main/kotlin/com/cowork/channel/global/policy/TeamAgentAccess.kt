package com.cowork.channel.global.policy

import com.cowork.channel.global.projection.ProjectionReadinessGate
import com.cowork.channel.global.projection.ProjectionStreams
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import team.themoment.sdk.exception.ExpectedException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

@Component
class TeamAgentAccess(
    private val jdbcTemplate: JdbcTemplate,
    private val projectionReadinessGate: ProjectionReadinessGate,
    private val projectionStreams: ProjectionStreams,
) {
    fun isAllowed(teamId: Long): Boolean {
        projectionReadinessGate.requireCaughtUp(setOf(projectionStreams.teamSetting))
        return jdbcTemplate.query(
            "SELECT agent_access_allowed FROM tb_team_agent_access_projections WHERE team_id = ?",
            { rs, _ -> rs.getBoolean("agent_access_allowed") },
            teamId,
        ).singleOrNull() ?: true
    }

    fun requireAllowed(teamId: Long) {
        if (!isAllowed(teamId)) throw ExpectedException(DENIED_MESSAGE, HttpStatus.FORBIDDEN)
    }

    fun apply(teamId: Long, allowed: Boolean, occurredAt: Instant) {
        jdbcTemplate.update(
            """
                INSERT INTO tb_team_agent_access_projections
                    (team_id, agent_access_allowed, source_occurred_at, agent_policy_ack_pending_at)
                VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    agent_access_allowed = IF(VALUES(source_occurred_at) >= source_occurred_at,
                        VALUES(agent_access_allowed), agent_access_allowed),
                    agent_policy_ack_pending_at = IF(VALUES(source_occurred_at) >= source_occurred_at,
                        VALUES(source_occurred_at), agent_policy_ack_pending_at),
                    source_occurred_at = GREATEST(VALUES(source_occurred_at), source_occurred_at)
            """.trimIndent(),
            teamId,
            allowed,
            LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC),
            LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC),
        )
    }

    companion object {
        const val DENIED_MESSAGE = "이 팀은 에이전트 접근을 허용하지 않습니다."
        const val DENIED_REASON = "TEAM_AGENT_ACCESS_DISABLED"
    }
}
