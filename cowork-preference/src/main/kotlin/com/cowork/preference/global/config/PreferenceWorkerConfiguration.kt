package com.cowork.preference.global.config

import com.cowork.preference.domain.access.projection.channel.handler.ChannelLifecycleProjectionHandler
import com.cowork.preference.domain.access.projection.dm.handler.DmParticipantProjectionHandler
import com.cowork.preference.domain.access.projection.project.handler.ProjectLifecycleProjectionHandler
import com.cowork.preference.domain.access.projection.team.handler.TeamMemberProjectionHandler
import com.cowork.preference.domain.setting.cache.PreferenceCache
import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.webhook.service.WebhookOperationReplay
import com.cowork.preference.global.coroutine.runCatchingCancellable
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.projection.checkpoint.repository.ProjectionCheckpointRepository
import com.cowork.preference.global.projection.consumer.ProjectionStateConsumer
import com.cowork.preference.global.projection.readiness.ProjectionReadiness
import com.cowork.preference.global.projection.snapshot.PreferenceSnapshotPublisher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.vaxcer.core.ApplicationWorker
import org.vaxcer.core.Configuration
import org.vaxcer.core.Qualifier
import org.vaxcer.core.Value
import org.vaxcer.core.Vaxel
import org.vaxcer.data.kafka.KafkaTopicInspector
import org.vaxcer.fixedDelayWorker
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Configuration
internal class PreferenceWorkerConfiguration(
    private val kafkaTopicInspector: KafkaTopicInspector,
    private val projectionCheckpointRepository: ProjectionCheckpointRepository,
    preferenceSnapshotPublisher: PreferenceSnapshotPublisher,
    private val preferenceSettingsStore: PreferenceSettingsStore,
    private val preferenceCache: PreferenceCache,
    private val webhookOperationReplay: WebhookOperationReplay,
    private val teamAgentPolicyAckRepository: TeamAgentPolicyAckRepository,
) : ApplicationWorker {
    companion object {
        private const val TEAM_SNAPSHOT_SOURCE = "cowork-team"
        private const val CHANNEL_SNAPSHOT_SOURCE = "cowork-channel"
        private const val PROJECT_SNAPSHOT_SOURCE = "cowork-project"
    }

    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Default)
    private val snapshotPublishers = listOf(
        preferenceSnapshotPublisher::publishAccountRolesIfLeader,
        preferenceSnapshotPublisher::publishTeamStateIfLeader,
        preferenceSnapshotPublisher::publishChannelRolePoliciesIfLeader,
        preferenceSnapshotPublisher::publishProjectAccessIfLeader,
        preferenceSnapshotPublisher::publishTeamAccessIfLeader,
        preferenceSnapshotPublisher::publishChannelAccessIfLeader,
        preferenceSnapshotPublisher::publishSettingStatesIfLeader,
        preferenceSnapshotPublisher::publishWebhooksIfLeader,
    )

    override fun start() {
        snapshotPublishers.forEach { publish ->
            scope.launch {
                do {
                    delay(1.seconds)
                } while (!publish())
            }
        }
    }

    override fun beginShutdown() = job.cancel()

    override fun stop() = runBlocking { job.cancelAndJoin() }

    @Vaxel
    fun teamMemberProjectionConsumer(
        @Value("\${kafka.group.id.team.member.projection:}") groupId: String,
        @Value("\${kafka.topic.team.member.event:}") topic: String,
        handler: TeamMemberProjectionHandler,
        @Qualifier("teamReadiness") readiness: ProjectionReadiness,
    ): ProjectionStateConsumer = ProjectionStateConsumer(
        group = groupId.ifBlank { "cowork-preference-team-member-projection" },
        topic = topic.ifBlank { "team.member.event" },
        expectedSnapshotSource = TEAM_SNAPSHOT_SOURCE,
        handler = handler,
        checkpointRepository = projectionCheckpointRepository,
        kafkaTopicInspector = kafkaTopicInspector,
        readiness = readiness,
        scope = scope,
    )

    @Vaxel
    fun channelLifecycleProjectionConsumer(
        @Value("\${kafka.group.id.channel.lifecycle.projection:}") groupId: String,
        @Value("\${kafka.topic.channel.event:}") topic: String,
        handler: ChannelLifecycleProjectionHandler,
        @Qualifier("channelReadiness") readiness: ProjectionReadiness,
    ): ProjectionStateConsumer = ProjectionStateConsumer(
        group = groupId.ifBlank { "cowork-preference-channel-lifecycle-projection" },
        topic = topic.ifBlank { "channel.event.v2" },
        expectedSnapshotSource = CHANNEL_SNAPSHOT_SOURCE,
        handler = handler,
        checkpointRepository = projectionCheckpointRepository,
        kafkaTopicInspector = kafkaTopicInspector,
        readiness = readiness,
        scope = scope,
    )

    @Vaxel
    fun projectLifecycleProjectionConsumer(
        @Value("\${kafka.group.id.project.lifecycle.projection:}") groupId: String,
        @Value("\${kafka.topic.project.event:}") topic: String,
        handler: ProjectLifecycleProjectionHandler,
        @Qualifier("projectReadiness") readiness: ProjectionReadiness,
    ): ProjectionStateConsumer = ProjectionStateConsumer(
        group = groupId.ifBlank { "cowork-preference-project-lifecycle-projection" },
        topic = topic.ifBlank { "project.event.v2" },
        expectedSnapshotSource = PROJECT_SNAPSHOT_SOURCE,
        handler = handler,
        checkpointRepository = projectionCheckpointRepository,
        kafkaTopicInspector = kafkaTopicInspector,
        readiness = readiness,
        scope = scope,
    )

    @Vaxel
    fun dmParticipantProjectionConsumer(
        @Value("\${kafka.group.id.dm.participant.projection:}") groupId: String,
        @Value("\${kafka.topic.dm.participant.state:}") topic: String,
        handler: DmParticipantProjectionHandler,
        @Qualifier("dmReadiness") readiness: ProjectionReadiness,
    ): ProjectionStateConsumer = ProjectionStateConsumer(
        group = groupId.ifBlank { "cowork-preference-dm-participant-projection" },
        topic = topic.ifBlank { "channel.dm-participant.state.v1" },
        expectedSnapshotSource = CHANNEL_SNAPSHOT_SOURCE,
        handler = handler,
        checkpointRepository = projectionCheckpointRepository,
        kafkaTopicInspector = kafkaTopicInspector,
        readiness = readiness,
        scope = scope,
    )

    @Vaxel
    fun expiryWorker(): ApplicationWorker = fixedDelayWorker("preference-expiry", 1.minutes, initialDelay = 1.minutes) {
        runCatchingCancellable { webhookOperationReplay.clearExpiredReplaySecrets() }
            .onFailure { logger().error("Failed to clear expired webhook response secrets", it) }
        runCatchingCancellable { teamAgentPolicyAckRepository.clearExpired() }
            .onFailure { logger().error("Failed to clear expired team agent policy acknowledgments", it) }
        checkExpiredStatuses()
    }

    @Vaxel
    fun cacheRepairWorker(): ApplicationWorker = fixedDelayWorker(
        "preference-cache-repair",
        1.seconds,
        initialDelay = 1.seconds,
        task = preferenceCache::repairPending,
    )

    @Vaxel
    fun projectionSnapshotWorker(): ApplicationWorker =
        fixedDelayWorker("preference-projection-snapshots", 5.minutes, initialDelay = 5.minutes) {
            snapshotPublishers.forEach { it() }
        }

    private suspend fun checkExpiredStatuses() {
        if (!preferenceCache.acquireExpiryLock()) return
        runCatchingCancellable {
            preferenceSettingsStore.clearExpiredStatuses().forEach { accountId ->
                logger().info("Status expired for accountId={}", accountId)
            }
        }.onFailure { logger().error("Error checking expired statuses", it) }
    }
}
