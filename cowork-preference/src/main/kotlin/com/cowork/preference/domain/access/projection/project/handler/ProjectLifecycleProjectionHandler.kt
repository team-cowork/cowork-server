package com.cowork.preference.domain.access.projection.project.handler

import com.cowork.preference.domain.access.projection.project.model.ProjectLifecycleRecordDecision
import com.cowork.preference.domain.access.projection.project.parser.ProjectLifecycleEventParser
import com.cowork.preference.domain.access.projection.project.repository.ProjectLifecycleProjectionRepository
import com.cowork.preference.domain.access.service.InitialResourceAccessService
import com.cowork.preference.domain.projectrole.repository.ProjectAccessStateRepository
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import com.cowork.preference.global.projection.checkpoint.repository.ProjectionCheckpointRepository
import com.cowork.preference.global.projection.consumer.ProjectionRecordHandler
import org.vaxcer.core.Component

@Component
class ProjectLifecycleProjectionHandler(
    private val projectLifecycleProjectionRepository: ProjectLifecycleProjectionRepository,
    private val projectionCheckpointRepository: ProjectionCheckpointRepository,
    private val projectAccessStateRepository: ProjectAccessStateRepository,
    private val initialResourceAccessService: InitialResourceAccessService,
) : ProjectionRecordHandler {
    override suspend fun apply(checkpoint: ProjectionCheckpoint, key: String?, value: String?): String? =
        when (val decision = ProjectLifecycleEventParser.parse(key, value)) {
            is ProjectLifecycleRecordDecision.Apply -> {
                projectionCheckpointRepository.applyAndAdvance(checkpoint) {
                    val applied = projectLifecycleProjectionRepository.apply(decision.event)
                    val initialized = if (decision.event.deleted || decision.event.initialReadGrant != null) {
                        projectLifecycleProjectionRepository.findById(decision.event.projectId)?.let { current ->
                            initialResourceAccessService.project(decision.event, current)
                        } ?: false
                    } else {
                        false
                    }
                    if (applied || initialized) {
                        projectAccessStateRepository.refresh(decision.event.projectId)
                    }
                }
                null
            }

            is ProjectLifecycleRecordDecision.Quarantine -> decision.reason
        }
}
