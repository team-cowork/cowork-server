package com.cowork.preference.domain.setting.repository

import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import io.vertx.kotlin.coroutines.coAwait
import io.vertx.sqlclient.Pool
import io.vertx.sqlclient.SqlClient
import io.vertx.sqlclient.Tuple
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class TeamAgentPolicyAckRepository(private val pool: Pool) {
    // Row locking orders this decision's commit with retirement of the same generation.
    suspend fun confirmAttempt(teamId: Long, attemptId: UUID, version: Instant): Boolean = pool.preparedQuery(
        """
            SELECT 1 FROM tb_chat_agent_policy_generations generation
            JOIN tb_team_agent_policy_attempt_acks chat ON chat.dataset_generation = generation.id
            WHERE NOT generation.retired
              AND chat.team_id = $1 AND chat.attempt_id = $2 AND chat.policy_version = $3
              AND chat.consumer_service = 'chat'
              AND EXISTS (
                  SELECT 1 FROM tb_team_agent_policy_attempt_acks
                  WHERE team_id = $1 AND attempt_id = $2 AND policy_version = $3 AND consumer_service = 'team'
              )
              AND EXISTS (
                  SELECT 1 FROM tb_team_agent_policy_attempt_acks
                  WHERE team_id = $1 AND attempt_id = $2 AND policy_version = $3 AND consumer_service = 'channel'
              )
            LIMIT 1 FOR SHARE OF generation
        """.trimIndent(),
    ).execute(Tuple.of(teamId, attemptId, version.atOffset(ZoneOffset.UTC))).coAwait().firstOrNull() != null

    suspend fun recordChat(teamId: Long, attemptId: UUID, version: Instant, generation: UUID) {
        pool.preparedQuery(
            "INSERT INTO tb_chat_agent_policy_generations (id) VALUES ($1) ON CONFLICT DO NOTHING",
        ).execute(Tuple.of(generation)).coAwait()
        pool.preparedQuery(
            """
            INSERT INTO tb_team_agent_policy_attempt_acks
                (attempt_id, team_id, consumer_service, policy_version, dataset_generation)
            SELECT $1, $2, 'chat', $3, id FROM tb_chat_agent_policy_generations WHERE id = $4 AND NOT retired
            FOR SHARE
            ON CONFLICT DO NOTHING
            """.trimIndent(),
        ).execute(Tuple.of(attemptId, teamId, version.atOffset(ZoneOffset.UTC), generation)).coAwait()
    }

    suspend fun retireChatGeneration(client: SqlClient, generation: UUID) {
        client.preparedQuery(
            """
            INSERT INTO tb_chat_agent_policy_generations (id, retired) VALUES ($1, true)
            ON CONFLICT (id) DO UPDATE SET retired = true
            """.trimIndent(),
        ).execute(Tuple.of(generation)).coAwait()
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
