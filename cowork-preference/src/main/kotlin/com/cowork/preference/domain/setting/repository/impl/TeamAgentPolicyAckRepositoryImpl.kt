package com.cowork.preference.domain.setting.repository.impl

import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Repository
internal class TeamAgentPolicyAckRepositoryImpl(private val databaseClient: DatabaseClient) :
    TeamAgentPolicyAckRepository {
    // Row locking orders this decision's commit with retirement of the same generation.
    override suspend fun confirmAttempt(teamId: Long, attemptId: UUID, version: Instant): Boolean = databaseClient.sql(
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
    )
        .bind(0, teamId)
        .bind(1, attemptId)
        .bind(2, version.atOffset(ZoneOffset.UTC))
        .mapTo<Int>().oneOrNull() != null

    override suspend fun recordChat(teamId: Long, attemptId: UUID, version: Instant, generation: UUID) {
        databaseClient.sql(
            "INSERT INTO tb_chat_agent_policy_generations (id) VALUES ($1) ON CONFLICT DO NOTHING",
        )
            .bind(0, generation)
            .execute()
        databaseClient.sql(
            """
            INSERT INTO tb_team_agent_policy_attempt_acks
                (attempt_id, team_id, consumer_service, policy_version, dataset_generation)
            SELECT $1, $2, 'chat', $3, id FROM tb_chat_agent_policy_generations WHERE id = $4 AND NOT retired
            FOR SHARE
            ON CONFLICT DO NOTHING
            """.trimIndent(),
        )
            .bind(0, attemptId)
            .bind(1, teamId)
            .bind(2, version.atOffset(ZoneOffset.UTC))
            .bind(3, generation)
            .execute()
    }

    override suspend fun retireChatGeneration(generation: UUID) {
        databaseClient.sql(
            """
            INSERT INTO tb_chat_agent_policy_generations (id, retired) VALUES ($1, true)
            ON CONFLICT (id) DO UPDATE SET retired = true
            """.trimIndent(),
        )
            .bind(0, generation)
            .execute()
    }

    override suspend fun record(consumerService: String, teamId: Long, attemptId: UUID, version: Instant) {
        databaseClient.sql(
            """
            INSERT INTO tb_team_agent_policy_attempt_acks (attempt_id, team_id, consumer_service, policy_version)
            VALUES ($1, $2, $3, $4)
            ON CONFLICT DO NOTHING
            """.trimIndent(),
        )
            .bind(0, attemptId)
            .bind(1, teamId)
            .bind(2, consumerService)
            .bind(3, version.atOffset(ZoneOffset.UTC))
            .execute()
    }

    override suspend fun clearExpired() {
        databaseClient.sql(
            "DELETE FROM tb_team_agent_policy_attempt_acks WHERE received_at < now() - INTERVAL '1 day'",
        )
            .execute()
    }

    override suspend fun quarantine(record: CommandQuarantineRecord) {
        databaseClient.sql(
            """
            INSERT INTO tb_team_agent_policy_ack_quarantine (topic, partition_id, record_offset, record_key, payload, reason)
            VALUES ($1, $2, $3, $4, $5, $6)
            ON CONFLICT DO NOTHING
            """.trimIndent(),
        )
            .bind(0, record.topic)
            .bind(1, record.partition)
            .bind(2, record.offset)
            .bindNullable(3, record.key)
            .bindNullable(4, record.payload)
            .bind(5, record.reason)
            .execute()
    }
}
