package com.cowork.preference.domain.access.projection.dm.handler

import com.cowork.preference.domain.access.projection.dm.model.DmParticipantRecordDecision
import com.cowork.preference.domain.access.projection.dm.parser.DmParticipantEventParser
import com.cowork.preference.domain.access.projection.dm.repository.DmParticipantProjectionRepository
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import com.cowork.preference.global.projection.checkpoint.repository.ProjectionCheckpointRepository
import com.cowork.preference.global.projection.consumer.ProjectionRecordHandler
import org.vaxcer.core.Component

@Component
class DmParticipantProjectionHandler(
    private val dmParticipantProjectionRepository: DmParticipantProjectionRepository,
    private val projectionCheckpointRepository: ProjectionCheckpointRepository,
) : ProjectionRecordHandler {
    override suspend fun apply(checkpoint: ProjectionCheckpoint, key: String?, value: String?): String? =
        when (val decision = DmParticipantEventParser.parse(key, value)) {
            is DmParticipantRecordDecision.Apply -> {
                projectionCheckpointRepository.applyAndAdvance(checkpoint) {
                    dmParticipantProjectionRepository.apply(decision.event)
                }
                null
            }

            is DmParticipantRecordDecision.Quarantine -> decision.reason
        }
}
