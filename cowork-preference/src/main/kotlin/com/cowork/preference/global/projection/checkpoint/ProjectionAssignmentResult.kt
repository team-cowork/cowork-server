package com.cowork.preference.global.projection.checkpoint

data class ProjectionAssignmentResult(
    val assigned: Map<Int, ProjectionCheckpointResolution>,
    val invalidCheckpoint: Boolean,
)
