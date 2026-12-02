package com.cowork.preference.domain.setting.repository

import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import io.vertx.kotlin.coroutines.coAwait
import io.vertx.sqlclient.Pool
import io.vertx.sqlclient.Tuple
import java.time.Instant
import java.time.ZoneOffset

internal class TeamAgentPolicyAckRepository(private val pool: Pool) {
    suspend fun appliedVersions(teamId: Long): Map<String, Instant> = pool.preparedQuery(
        "SELECT consumer_service, policy_version FROM tb_team_agent_policy_acknowledgments WHERE team_id = $1",
    ).execute(Tuple.of(teamId)).coAwait().associate { row ->
        row.getString("consumer_service") to row.getOffsetDateTime("policy_version").toInstant()
    }

    suspend fun record(consumerService: String, teamId: Long, version: Instant) {
        pool.preparedQuery(
            """
            INSERT INTO tb_team_agent_policy_acknowledgments (team_id, consumer_service, policy_version)
            VALUES ($1, $2, $3)
            ON CONFLICT (team_id, consumer_service) DO UPDATE SET policy_version = EXCLUDED.policy_version
            WHERE EXCLUDED.policy_version > tb_team_agent_policy_acknowledgments.policy_version
            """.trimIndent(),
        ).execute(Tuple.of(teamId, consumerService, version.atOffset(ZoneOffset.UTC))).coAwait()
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
