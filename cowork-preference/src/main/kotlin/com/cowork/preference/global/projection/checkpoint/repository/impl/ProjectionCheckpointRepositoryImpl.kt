package com.cowork.preference.global.projection.checkpoint.repository.impl

import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.projection.checkpoint.ProjectionAssignmentResult
import com.cowork.preference.global.projection.checkpoint.ProjectionBarrier
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpointPolicy
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpointResolution
import com.cowork.preference.global.projection.checkpoint.ProjectionPartitionRange
import com.cowork.preference.global.projection.checkpoint.QuarantinedProjectionRecord
import com.cowork.preference.global.projection.checkpoint.repository.ProjectionCheckpointRepository
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient

@Repository
class ProjectionCheckpointRepositoryImpl(
    private val databaseClient: DatabaseClient,
    private val preferenceTransactionManager: PreferenceTransactionManager,
) : ProjectionCheckpointRepository {

    override suspend fun loadBarriers(consumerGroup: String, topic: String): Map<Int, ProjectionBarrier> =
        databaseClient.sql(
            """
            SELECT partition_id, topic_id, target_offset
            FROM tb_projection_consumer_barriers
            WHERE consumer_group = $1 AND topic = $2
            """.trimIndent(),
        )
            .bind(0, consumerGroup)
            .bind(1, topic)
            .map { row ->
                row.get<Int>("partition_id") to ProjectionBarrier(
                    topicId = row.get<String>("topic_id"),
                    targetOffset = row.get<Long>("target_offset"),
                )
            }.list().toMap()

    override suspend fun initializeAssignment(
        consumerGroup: String,
        topic: String,
        topicId: String,
        ranges: List<ProjectionPartitionRange>,
        assignedPartitions: Set<Int>,
    ): ProjectionAssignmentResult = databaseClient.transactional {
        val existing = load(consumerGroup, topic)
        val assigned = mutableMapOf<Int, ProjectionCheckpointResolution>()
        var invalidCheckpoint = false
        ranges.sortedBy { it.partition }.forEach { range ->
            val resolution = ProjectionCheckpointPolicy.resolve(
                stored = existing[range.partition],
                beginningOffset = range.beginningOffset,
                endOffset = range.endOffset,
                currentTopicId = topicId,
            )
            upsertBarrier(consumerGroup, topic, topicId, range)
            ensureCheckpoint(consumerGroup, topic, range.partition, resolution)
            if (resolution.invalidCheckpointOffset != null || existing[range.partition]?.invalidRecordOffset != null) {
                invalidCheckpoint = true
            }
            if (range.partition in assignedPartitions) assigned[range.partition] = resolution
        }
        ProjectionAssignmentResult(assigned, invalidCheckpoint)
    }

    override suspend fun completeSnapshot(checkpoint: ProjectionCheckpoint, markerOffset: Long) {
        databaseClient.transactional {
            val updated = databaseClient.sql(
                """
                UPDATE tb_projection_consumer_checkpoints
                SET snapshot_completed_offset = GREATEST(COALESCE(snapshot_completed_offset, -1), $1),
                    updated_at = now()
                WHERE consumer_group = $2 AND topic = $3 AND partition_id = $4
                  AND topic_id = $5
                """.trimIndent(),
            )
                .bind(0, markerOffset)
                .bind(1, checkpoint.consumerGroup)
                .bind(2, checkpoint.topic)
                .bind(3, checkpoint.partition)
                .bind(4, checkpoint.topicId)
                .execute()
            check(updated == 1L) { "projection snapshot topic generation mismatch" }
            upsertMonotonic(checkpoint)
        }
    }

    override suspend fun quarantineAndAdvance(checkpoint: ProjectionCheckpoint, record: QuarantinedProjectionRecord) {
        databaseClient.transactional {
            databaseClient.sql(
                """
                INSERT INTO tb_projection_quarantine
                    (consumer_group, topic, partition_id, record_offset, record_key, payload, reason)
                VALUES ($1, $2, $3, $4, $5, $6, $7)
                ON CONFLICT (consumer_group, topic, partition_id, record_offset) DO NOTHING
                """.trimIndent(),
            )
                .bind(0, checkpoint.consumerGroup)
                .bind(1, checkpoint.topic)
                .bind(2, checkpoint.partition)
                .bind(3, checkpoint.nextOffset - 1)
                .bindNullable(4, record.key)
                .bindNullable(5, record.payload)
                .bind(6, record.reason)
                .execute()
            latchInvalidRecordAndAdvance(checkpoint)
        }
    }

    override suspend fun applyAndAdvance(checkpoint: ProjectionCheckpoint, applyProjection: suspend () -> Unit) {
        preferenceTransactionManager.write {
            applyProjection()
            upsertMonotonic(checkpoint)
        }
    }

    override suspend fun load(consumerGroup: String, topic: String): Map<Int, ProjectionCheckpoint> =
        databaseClient.sql(
            """
            SELECT partition_id, topic_id, next_offset, invalid_checkpoint_offset,
                   invalid_record_offset, snapshot_completed_offset
            FROM tb_projection_consumer_checkpoints
            WHERE consumer_group = $1 AND topic = $2
            """.trimIndent(),
        )
            .bind(0, consumerGroup)
            .bind(1, topic)
            .map { row ->
                val partition = row.get<Int>("partition_id")
                partition to ProjectionCheckpoint(
                    consumerGroup = consumerGroup,
                    topic = topic,
                    partition = partition,
                    nextOffset = row.get<Long>("next_offset"),
                    topicId = row.get<String>("topic_id"),
                    invalidCheckpointOffset = row.getOrNull<Long>("invalid_checkpoint_offset"),
                    invalidRecordOffset = row.getOrNull<Long>("invalid_record_offset"),
                    snapshotCompletedOffset = row.getOrNull<Long>("snapshot_completed_offset"),
                )
            }.list().toMap()

    private suspend fun upsertBarrier(
        consumerGroup: String,
        topic: String,
        topicId: String,
        range: ProjectionPartitionRange,
    ) {
        databaseClient.sql(
            """
            INSERT INTO tb_projection_consumer_barriers
                (consumer_group, topic, partition_id, topic_id, target_offset)
            VALUES ($1, $2, $3, $4, $5)
            ON CONFLICT (consumer_group, topic, partition_id)
            DO UPDATE SET
                target_offset = CASE
                    WHEN tb_projection_consumer_barriers.topic_id = EXCLUDED.topic_id
                        THEN GREATEST(tb_projection_consumer_barriers.target_offset, EXCLUDED.target_offset)
                    ELSE EXCLUDED.target_offset
                END,
                topic_id = EXCLUDED.topic_id,
                captured_at = now()
            """.trimIndent(),
        )
            .bind(0, consumerGroup)
            .bind(1, topic)
            .bind(2, range.partition)
            .bind(3, topicId)
            .bind(4, range.endOffset)
            .execute()
    }

    private suspend fun ensureCheckpoint(
        consumerGroup: String,
        topic: String,
        partition: Int,
        resolution: ProjectionCheckpointResolution,
    ) {
        databaseClient.sql(
            """
            INSERT INTO tb_projection_consumer_checkpoints
                (consumer_group, topic, partition_id, topic_id, next_offset,
                 invalid_checkpoint_offset, snapshot_completed_offset)
            VALUES ($1, $2, $3, $4, $5, $6, NULL)
            ON CONFLICT (consumer_group, topic, partition_id)
            DO UPDATE SET
                snapshot_completed_offset = CASE
                    WHEN tb_projection_consumer_checkpoints.topic_id <> EXCLUDED.topic_id THEN NULL
                    ELSE tb_projection_consumer_checkpoints.snapshot_completed_offset
                END,
                invalid_checkpoint_offset = CASE
                    WHEN tb_projection_consumer_checkpoints.topic_id <> EXCLUDED.topic_id
                        THEN tb_projection_consumer_checkpoints.next_offset
                    ELSE COALESCE(
                        tb_projection_consumer_checkpoints.invalid_checkpoint_offset,
                        EXCLUDED.invalid_checkpoint_offset
                    )
                END,
                topic_id = EXCLUDED.topic_id,
                updated_at = now()
            """.trimIndent(),
        )
            .bind(0, consumerGroup)
            .bind(1, topic)
            .bind(2, partition)
            .bind(3, resolution.topicId)
            .bind(4, resolution.seekOffset)
            .bindNullable(5, resolution.invalidCheckpointOffset)
            .execute()
    }

    private suspend fun upsertMonotonic(checkpoint: ProjectionCheckpoint) {
        val updated = databaseClient.sql(
            """
            INSERT INTO tb_projection_consumer_checkpoints
                (consumer_group, topic, partition_id, topic_id, next_offset)
            VALUES ($1, $2, $3, $4, $5)
            ON CONFLICT (consumer_group, topic, partition_id)
            DO UPDATE SET
                next_offset = GREATEST(tb_projection_consumer_checkpoints.next_offset, EXCLUDED.next_offset),
                updated_at = now()
            WHERE tb_projection_consumer_checkpoints.topic_id = EXCLUDED.topic_id
            """.trimIndent(),
        )
            .bind(0, checkpoint.consumerGroup)
            .bind(1, checkpoint.topic)
            .bind(2, checkpoint.partition)
            .bind(3, checkpoint.topicId)
            .bind(4, checkpoint.nextOffset)
            .execute()
        check(updated == 1L) { "projection checkpoint topic generation mismatch" }
    }

    private suspend fun latchInvalidRecordAndAdvance(checkpoint: ProjectionCheckpoint) {
        val recordOffset = checkpoint.nextOffset - 1
        val updated = databaseClient.sql(
            """
            UPDATE tb_projection_consumer_checkpoints
            SET next_offset = GREATEST(next_offset, $1),
                invalid_record_offset = GREATEST(COALESCE(invalid_record_offset, -1), $2),
                updated_at = now()
            WHERE consumer_group = $3 AND topic = $4 AND partition_id = $5
              AND topic_id = $6
            """.trimIndent(),
        )
            .bind(0, checkpoint.nextOffset)
            .bind(1, recordOffset)
            .bind(2, checkpoint.consumerGroup)
            .bind(3, checkpoint.topic)
            .bind(4, checkpoint.partition)
            .bind(5, checkpoint.topicId)
            .execute()
        check(updated == 1L) { "projection checkpoint topic generation mismatch" }
    }
}
