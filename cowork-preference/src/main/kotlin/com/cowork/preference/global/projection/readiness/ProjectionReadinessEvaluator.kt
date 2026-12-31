package com.cowork.preference.global.projection.readiness

import com.cowork.preference.global.projection.checkpoint.ProjectionBarrier
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import org.vaxcer.data.kafka.KafkaTopicState

object ProjectionReadinessEvaluator {
    fun evaluate(
        barriers: Map<Int, ProjectionBarrier>,
        checkpoints: Map<Int, ProjectionCheckpoint>,
        topicState: KafkaTopicState,
    ): ProjectionReadinessEvaluation {
        val topicId = topicState.topicId.toString()
        val partitions = topicState.partitions.keys
        if (partitions.isEmpty()) return unavailable("topic has no partitions")
        if (barriers.keys != partitions || checkpoints.keys != partitions) {
            return unavailable("shared projection state does not match topic partition topology")
        }

        partitions.sorted().forEach { partition ->
            val barrier = requireNotNull(barriers[partition])
            val checkpoint = requireNotNull(checkpoints[partition])
            val range = requireNotNull(topicState.partitions[partition])
            if (barrier.topicId != topicId || checkpoint.topicId != topicId) {
                return unavailable("topic generation changed for partition $partition")
            }
            if (checkpoint.invalidCheckpointOffset != null) {
                return unavailable("checkpoint requires manual rebuild for partition $partition")
            }
            if (checkpoint.invalidRecordOffset != null) {
                return unavailable("invalid record requires manual rebuild for partition $partition")
            }
            val markerOffset = checkpoint.snapshotCompletedOffset
                ?: return unavailable("snapshot completion marker missing for partition $partition")
            if (checkpoint.nextOffset <= markerOffset) {
                return unavailable("snapshot completion marker checkpoint is not atomic for partition $partition")
            }
            if (markerOffset < range.startOffset) {
                return unavailable("snapshot completion marker is behind partition $partition retained history")
            }
            if (checkpoint.nextOffset > range.endOffsetExclusive) {
                return unavailable("checkpoint is ahead of partition $partition log end")
            }
            if (barrier.targetOffset > range.endOffsetExclusive) {
                return unavailable("startup barrier is ahead of partition $partition log end")
            }
            if (checkpoint.nextOffset < barrier.targetOffset) {
                return unavailable("checkpoint has not reached partition $partition startup barrier")
            }
            if (checkpoint.nextOffset < range.endOffsetExclusive) {
                return unavailable("checkpoint has not reached partition $partition high-watermark")
            }
        }
        return ProjectionReadinessEvaluation(true, "projection caught up after source snapshot completion")
    }

    private fun unavailable(reason: String) = ProjectionReadinessEvaluation(false, reason)
}
