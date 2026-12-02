package com.cowork.preference.domain.setting.repository

import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import io.vertx.kotlin.coroutines.coAwait
import io.vertx.sqlclient.Pool
import io.vertx.sqlclient.Tuple
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class TeamAgentPolicyAckRepository(private val pool: Pool) {
    suspend fun appliedVersions(teamId: Long, attemptId: UUID): Map<String, Instant> = pool.preparedQuery(
        "SELECT consumer_service, policy_version FROM tb_team_agent_policy_attempt_acks " +
            "WHERE team_id = $1 AND attempt_id = $2",
    ).execute(Tuple.of(teamId, attemptId)).coAwait().associate { row ->
        row.getString("consumer_service") to row.getOffsetDateTime("policy_version").toInstant()
    }

    suspend fun record(consumerService: String, teamId: Long, attemptId: UUID, version: Instant) {
        pool.preparedQuery(
            """
            INSERT INTO tb_team_agent_policy_attempt_acks (attempt_id, team_id, consumer_service, policy_version)
            VALUES ($1, $2, $3, $4)
            ON CONFLICT DO NOTHING
            """.trimIndent(),
        ).execute(Tuple.of(attemptId, teamId, consumerService, version.atOffset(ZoneOffset.UTC))).coAwait()
    }

    suspend fun clearExpired() {
        pool.query(
            "DELETE FROM tb_team_agent_policy_attempt_acks WHERE received_at < now() - INTERVAL '1 day'",
        ).execute().coAwait()
    }

    suspend fun quarantine(record: CommandQuarantineRecord) {
        pool.preparedQuery(
            """
            INSERT INTO tb_team_agent_policy_ack_quarantine (topic, partition_id, record_offset, record_key, payload, reason)
            VALUES ($1, $2, $3, $4, $5, $6)
            ON CONFLICT DO NOTHING
            """.trimIndent(),
        ).execute(
            Tuple.of(record.topic, record.partition, record.offset, record.key, record.payload, record.reason),
        ).coAwait()
    }
}
