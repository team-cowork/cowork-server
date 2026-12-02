package com.cowork.team.domain.teamMember.consumer

import com.cowork.team.global.outbox.OutboxWriter
import com.cowork.team.global.projection.ProjectionReadinessState
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.time.ZoneOffset

@Component
class TeamAgentPolicyAckPublisher(
    private val jdbcTemplate: JdbcTemplate,
    private val outboxWriter: OutboxWriter,
    private val projectionReadinessState: ProjectionReadinessState,
) {
    @Scheduled(fixedDelay = 500)
    @Transactional
    fun enqueueAppliedVersions() {
        if (!projectionReadinessState.isReady()) return

        val pending = jdbcTemplate.query(
            """
            SELECT team_id, agent_policy_ack_pending_at FROM tb_team_setting_projections
            WHERE agent_policy_ack_pending_at IS NOT NULL
            ORDER BY agent_policy_ack_pending_at, team_id
            LIMIT 100 FOR UPDATE SKIP LOCKED
            """.trimIndent(),
        ) { row, _ ->
            row.getLong("team_id") to row.getObject("agent_policy_ack_pending_at", LocalDateTime::class.java)
        }
        for ((teamId, version) in pending) {
            outboxWriter.enqueue(
                "team.agent-policy-applied.event.v1",
                teamId.toString(),
                mapOf("teamId" to teamId, "version" to version.toInstant(ZoneOffset.UTC).toString()),
            )
            jdbcTemplate.update(
                "UPDATE tb_team_setting_projections SET agent_policy_ack_pending_at = NULL WHERE team_id = ?",
                teamId,
            )
        }
    }
}
