package com.cowork.preference.global.projection.checkpoint.repository

import com.cowork.preference.global.projection.checkpoint.ProjectionAssignmentResult
import com.cowork.preference.global.projection.checkpoint.ProjectionBarrier
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import com.cowork.preference.global.projection.checkpoint.ProjectionPartitionRange
import com.cowork.preference.global.projection.checkpoint.QuarantinedProjectionRecord

interface ProjectionCheckpointRepository {
    suspend fun load(consumerGroup: String, topic: String): Map<Int, ProjectionCheckpoint>

    suspend fun loadBarriers(consumerGroup: String, topic: String): Map<Int, ProjectionBarrier>

    suspend fun initializeAssignment(
        consumerGroup: String,
        topic: String,
        topicId: String,
        ranges: List<ProjectionPartitionRange>,
        assignedPartitions: Set<Int>,
    ): ProjectionAssignmentResult

    suspend fun completeSnapshot(checkpoint: ProjectionCheckpoint, markerOffset: Long)

    suspend fun quarantineAndAdvance(checkpoint: ProjectionCheckpoint, record: QuarantinedProjectionRecord)

    suspend fun applyAndAdvance(checkpoint: ProjectionCheckpoint, applyProjection: suspend () -> Unit)
}
