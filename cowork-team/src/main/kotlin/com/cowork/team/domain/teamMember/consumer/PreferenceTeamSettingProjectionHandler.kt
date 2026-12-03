package com.cowork.team.domain.teamMember.consumer

import com.cowork.team.global.toProjectionPrecision
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.time.ZoneOffset

@Component
class PreferenceTeamSettingProjectionHandler(
    private val jdbcTemplate: JdbcTemplate,
    private val teamAgentPolicyAckPublisher: TeamAgentPolicyAckPublisher,
) {
    @Transactional
    fun handle(event: PreferenceTeamSettingEvent) {
        val version = LocalDateTime.ofInstant(event.occurredAt.toProjectionPrecision(), ZoneOffset.UTC)
        val example = event.nicknameFormatExample?.takeIf { it.isNotBlank() }
        jdbcTemplate.update(
            """
            INSERT INTO tb_team_setting_projections
                (team_id, nickname_format_enforced, nickname_format_example, source_occurred_at, agent_access_allowed)
            VALUES (?, ?, ?, ?, COALESCE(?, TRUE))
            ON DUPLICATE KEY UPDATE
                nickname_format_enforced = IF(VALUES(source_occurred_at) >= source_occurred_at,
                    VALUES(nickname_format_enforced), nickname_format_enforced),
                nickname_format_example = IF(VALUES(source_occurred_at) >= source_occurred_at,
                    VALUES(nickname_format_example), nickname_format_example),
                agent_access_allowed = IF(VALUES(source_occurred_at) >= source_occurred_at,
                    COALESCE(?, agent_access_allowed), agent_access_allowed),
                source_occurred_at = GREATEST(VALUES(source_occurred_at), source_occurred_at)
            """.trimIndent(),
            event.teamId,
            event.nicknameFormatEnforced == true && example != null,
            example,
            version,
            event.agentAccessAllowed,
            event.agentAccessAllowed,
        )

        val attemptId = event.agentPolicyAttemptId
        val expiresAt = event.agentPolicyAttemptExpiresAt
        if (attemptId != null && expiresAt != null) {
            teamAgentPolicyAckPublisher.stageAppliedAttempt(event.teamId, attemptId, version, expiresAt)
        }
    }
}
