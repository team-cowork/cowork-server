package com.cowork.preference.domain.access.projection.channel.handler

import com.cowork.preference.domain.access.projection.channel.model.ChannelLifecycleRecordDecision
import com.cowork.preference.domain.access.projection.channel.parser.ChannelLifecycleEventParser
import com.cowork.preference.domain.access.service.ChannelLifecycleService
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import com.cowork.preference.global.projection.checkpoint.repository.ProjectionCheckpointRepository
import com.cowork.preference.global.projection.consumer.ProjectionRecordHandler
import org.vaxcer.core.Component

@Component
class ChannelLifecycleProjectionHandler(
    private val channelLifecycleService: ChannelLifecycleService,
    private val projectionCheckpointRepository: ProjectionCheckpointRepository,
) : ProjectionRecordHandler {
    override suspend fun apply(checkpoint: ProjectionCheckpoint, key: String?, value: String?): String? =
        when (val decision = ChannelLifecycleEventParser.parse(key, value)) {
            is ChannelLifecycleRecordDecision.Apply -> {
                projectionCheckpointRepository.applyAndAdvance(checkpoint) {
                    channelLifecycleService.apply(decision.event)
                }
                null
            }

            is ChannelLifecycleRecordDecision.Quarantine -> decision.reason
        }
}
