package com.cowork.preference.global.projection.snapshot

import com.cowork.preference.domain.accountrole.event.AccountRoleEvents
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.domain.channelrole.event.ChannelRolePolicyEvents
import com.cowork.preference.domain.channelrole.repository.ChannelAccessStateRepository
import com.cowork.preference.domain.channelrole.repository.ChannelRolePolicyRepository
import com.cowork.preference.domain.notification.event.NotificationEvents
import com.cowork.preference.domain.notification.repository.NotificationRepository
import com.cowork.preference.domain.projectrole.repository.ProjectAccessStateRepository
import com.cowork.preference.domain.setting.event.SettingEvents
import com.cowork.preference.domain.setting.model.ResourceSettingState
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.repository.PreferenceRepository
import com.cowork.preference.domain.teamrole.event.TeamRoleEvents
import com.cowork.preference.domain.teamrole.model.AccountTeamRole
import com.cowork.preference.domain.teamrole.repository.TeamAccessStateRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleAssignmentRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.domain.webhook.event.WebhookEvents
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.global.coroutine.runCatchingCancellable
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.database.PreferenceTransactionManager.SnapshotSession
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.messaging.event.PreferenceTopics
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.projection.broker.inspectProjectionTopic
import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import com.cowork.preference.global.projection.snapshot.ProjectionSnapshotCompletionEvents
import org.vaxcer.core.Component
import org.vaxcer.core.Qualifier
import org.vaxcer.data.kafka.KafkaTopicInspector
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Component
class PreferenceSnapshotPublisher(
    private val projectAccessStateRepository: ProjectAccessStateRepository,
    @Qualifier("projectAccessReadiness") private val projectAccessReadiness: ProjectionReadinessView,
    private val teamAccessStateRepository: TeamAccessStateRepository,
    private val channelAccessStateRepository: ChannelAccessStateRepository,
    private val notificationRepository: NotificationRepository,
    private val preferenceRepository: PreferenceRepository,
    private val teamRoleRepository: TeamRoleRepository,
    private val teamRoleAssignmentRepository: TeamRoleAssignmentRepository,
    private val channelRolePolicyRepository: ChannelRolePolicyRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
    private val kafkaTopicInspector: KafkaTopicInspector,
    @Qualifier("teamReadiness") private val teamStateReadiness: ProjectionReadinessView,
    @Qualifier("channelRolePolicyReadiness") private val channelRolePolicyReadiness: ProjectionReadinessView,
    private val webhookRepository: WebhookRepository? = null,
    @Qualifier("channelReadiness") private val webhookReadiness: ProjectionReadinessView? = null,
    private val accountRoleRepository: AccountRoleRepository? = null,
) {

    suspend fun publishAccountRolesIfLeader(): Boolean {
        val repository = accountRoleRepository ?: return false
        return publishIfLeader("account role", setOf(PreferenceTopics.ACCOUNT_ROLE_TOPIC), null) { snapshotSession ->
            snapshotSession.write {
                repository.findAllForShare().forEach {
                    preferenceOutboxRepository.enqueue(AccountRoleEvents.roleChanged(it))
                }
                repository.findAllAssignmentsForShare().forEach {
                    preferenceOutboxRepository.enqueue(AccountRoleEvents.assignmentChanged(it))
                }
            }
            "account role policies"
        }
    }

    /** team.member.event만 변경할 수 있는 aggregate이므로 채널 projection readiness를 기다리지 않는다. */
    suspend fun publishTeamStateIfLeader(): Boolean = publishIfLeader(
        aggregate = "team state",
        topics = TEAM_STATE_TOPICS,
        upstreamReadiness = teamStateReadiness,
    ) { snapshotSession ->
        val notificationCount = publishNotificationSettings(snapshotSession)
        val roleCount = publishRoles(snapshotSession)
        val assignmentCount = publishAssignments(snapshotSession)
        val memberFenceCount = publishMemberFences(snapshotSession)
        val githubRepoSettingCount = publishGithubRepoSettings(snapshotSession)
        "notificationCount=$notificationCount roleCount=$roleCount assignmentCount=$assignmentCount " +
            "memberFenceCount=$memberFenceCount githubRepoSettingCount=$githubRepoSettingCount"
    }

    /** 팀 삭제와 채널 삭제가 모두 정책을 정리하므로 두 upstream projection이 따라잡은 뒤에만 완료를 알린다. */
    suspend fun publishChannelRolePoliciesIfLeader(): Boolean = publishIfLeader(
        aggregate = "channel role policy",
        topics = CHANNEL_ROLE_POLICY_TOPICS,
        upstreamReadiness = channelRolePolicyReadiness,
    ) { snapshotSession ->
        "channelRolePolicyCount=${publishChannelRolePolicies(snapshotSession)}"
    }

    suspend fun publishProjectAccessIfLeader(): Boolean = publishIfLeader(
        aggregate = "project access",
        topics = setOf(PreferenceTopics.PROJECT_ACCESS_STATE_TOPIC),
        upstreamReadiness = projectAccessReadiness,
    ) { snapshotSession ->
        snapshotSession.write { projectAccessStateRepository.publishSnapshot() }
        "project access states"
    }

    /** 팀 권한 판정은 팀 멤버와 팀 역할만 읽으므로 팀 멤버 projection만 기다린다. */
    suspend fun publishTeamAccessIfLeader(): Boolean = publishIfLeader(
        aggregate = "team access",
        topics = setOf(PreferenceTopics.TEAM_ACCESS_STATE_TOPIC),
        upstreamReadiness = teamStateReadiness,
    ) { snapshotSession ->
        snapshotSession.write { teamAccessStateRepository.publishSnapshot() }
        "team access states"
    }

    /** 채널 권한 판정은 팀 멤버, 팀 역할, 채널 수명주기를 읽으므로 두 projection이 따라잡은 뒤에만 완료를 알린다. */
    suspend fun publishChannelAccessIfLeader(): Boolean = publishIfLeader(
        aggregate = "channel access",
        topics = setOf(PreferenceTopics.CHANNEL_ACCESS_STATE_TOPIC),
        upstreamReadiness = channelRolePolicyReadiness,
    ) { snapshotSession ->
        snapshotSession.write { channelAccessStateRepository.publishSnapshot() }
        "channel access states"
    }

    /** 계정, 팀, 텍스트·음성 채널 설정은 preference만 바꾸므로 upstream projection을 기다리지 않는다. */
    suspend fun publishSettingStatesIfLeader(): Boolean = publishIfLeader(
        aggregate = "setting state",
        topics = SETTING_STATE_TOPICS,
        upstreamReadiness = null,
    ) { snapshotSession ->
        val accountCount = publishSettingStates(snapshotSession, ResourceType.ACCOUNT) {
            SettingEvents.accountSettingState(it.resourceId, it.settings, it.stateOccurredAt, snapshot = true)
        }
        val teamCount = publishSettingStates(snapshotSession, ResourceType.TEAM) {
            SettingEvents.teamSettingState(it.resourceId, it.settings, it.stateOccurredAt, snapshot = true)
        }
        val textChannelCount = publishSettingStates(snapshotSession, ResourceType.TEXT_CHANNEL) {
            SettingEvents.textChannelSettingState(it.resourceId, it.settings, it.stateOccurredAt, snapshot = true)
        }
        val voiceChannelCount = publishSettingStates(snapshotSession, ResourceType.VOICE_CHANNEL) {
            SettingEvents.voiceChannelSettingState(it.resourceId, it.settings, it.stateOccurredAt, snapshot = true)
        }
        "accountSettingCount=$accountCount teamSettingCount=$teamCount " +
            "textChannelSettingCount=$textChannelCount voiceChannelSettingCount=$voiceChannelCount"
    }

    suspend fun publishWebhooksIfLeader(): Boolean {
        val repository = webhookRepository ?: return false
        val readiness = webhookReadiness ?: return false
        return publishIfLeader(
            aggregate = "webhook state",
            topics = setOf(PreferenceTopics.WEBHOOK_STATE_TOPIC),
            upstreamReadiness = readiness,
        ) { snapshotSession ->
            var afterId = 0L
            var count = 0
            while (true) {
                val page = snapshotSession.write {
                    repository.snapshotPage(afterId, PAGE_SIZE).also { rows ->
                        preferenceOutboxRepository.enqueueAll(
                            rows.map {
                                WebhookEvents.webhookState(it, snapshot = true)
                            },
                        )
                    }
                }
                if (page.isEmpty()) break
                count += page.size
                afterId = page.last().id
            }
            "webhookCount=$count"
        }
    }

    private suspend fun publishIfLeader(
        aggregate: String,
        topics: Set<String>,
        upstreamReadiness: ProjectionReadinessView?,
        publishStates: suspend (SnapshotSession) -> String,
    ): Boolean {
        if (upstreamReadiness?.isReady == false) {
            logger().info("Deferred {} projection snapshot until upstream projections are ready", aggregate)
            return false
        }
        var upstreamLost = false
        return runCatchingCancellable {
            preferenceTransactionManager.withProjectionSnapshotLock { snapshotSession ->
                val counts = publishStates(snapshotSession)
                // Upstream owners republish full snapshots every few minutes, so readiness drops while this
                // replica consumes them. Skip the marker and retry on the next run, without an error alert.
                // (Kim Tae Eun, 2026-12-22T01:02:38Z)
                if (upstreamReadiness != null && !upstreamReadiness.isReady) {
                    upstreamLost = true
                    logger().warn(
                        "Deferred {} projection snapshot completion because upstream projections fell behind: {}",
                        aggregate,
                        upstreamReadiness.snapshot().reason,
                    )
                    return@withProjectionSnapshotLock
                }
                publishCompletionMarkers(snapshotSession, topics)
                logger().info("Published {} projection snapshot {}", aggregate, counts)
            } && !upstreamLost
        }.onFailure {
            logger().error("Failed {} projection snapshot; next scheduled run will retry", aggregate, it)
        }.getOrDefault(false)
    }

    private suspend fun publishCompletionMarkers(snapshotSession: SnapshotSession, topics: Set<String>) {
        val snapshotId = UUID.randomUUID().toString()
        val occurredAt = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val topicPartitions = topics.associateWith { topic ->
            kafkaTopicInspector.inspectProjectionTopic(topic).partitions.keys
        }
        val events = ProjectionSnapshotCompletionEvents.create(topicPartitions, snapshotId, occurredAt)
        check(events.isNotEmpty()) { "Projection snapshot topics have no partitions" }
        snapshotSession.write {
            preferenceOutboxRepository.enqueueAll(events)
        }
    }

    private suspend fun publishNotificationSettings(snapshotSession: SnapshotSession): Int {
        var afterAccountId = -1L
        var afterChannelId = -1L
        var published = 0
        while (true) {
            val page = snapshotSession.write {
                val lockedPage = notificationRepository.findPageForShare(
                    afterAccountId,
                    afterChannelId,
                    PAGE_SIZE,
                )
                preferenceOutboxRepository.enqueueAll(
                    lockedPage.map(NotificationEvents::channelNotificationChanged),
                )
                lockedPage
            }
            if (page.isEmpty()) return published
            published += page.size
            val last = page.last()
            afterAccountId = last.accountId
            afterChannelId = last.channelId
        }
    }

    private suspend fun publishRoles(snapshotSession: SnapshotSession): Int {
        var afterTeamId = -1L
        var afterRoleId = -1L
        var published = 0
        while (true) {
            val page = snapshotSession.write {
                val lockedPage = teamRoleRepository.findRoleStatePage(
                    afterTeamId,
                    afterRoleId,
                    PAGE_SIZE,
                )
                preferenceOutboxRepository.enqueueAll(
                    lockedPage.map { state ->
                        state.role?.let { role ->
                            TeamRoleEvents.roleUpserted(role, state.stateOccurredAt)
                        } ?: TeamRoleEvents.roleDeleted(state.teamId, state.roleId, state.stateOccurredAt)
                    },
                )
                lockedPage
            }
            if (page.isEmpty()) return published
            published += page.size
            val last = page.last()
            afterTeamId = last.teamId
            afterRoleId = last.roleId
        }
    }

    private suspend fun publishAssignments(snapshotSession: SnapshotSession): Int {
        var afterTeamId = -1L
        var afterAccountId = -1L
        var afterRoleId = -1L
        var published = 0
        while (true) {
            val page = snapshotSession.write {
                val lockedPage = teamRoleAssignmentRepository.findAssignmentStatePage(
                    afterTeamId,
                    afterAccountId,
                    afterRoleId,
                    PAGE_SIZE,
                )
                preferenceOutboxRepository.enqueueAll(
                    lockedPage.map { state ->
                        state.assignment?.let { assignment ->
                            TeamRoleEvents.assignmentUpserted(assignment, state.stateOccurredAt)
                        } ?: TeamRoleEvents.assignmentDeleted(
                            AccountTeamRole(
                                state.accountId,
                                state.teamId,
                                state.roleId,
                            ),
                            state.stateOccurredAt,
                        )
                    },
                )
                lockedPage
            }
            if (page.isEmpty()) return published
            published += page.size
            val last = page.last()
            afterTeamId = last.teamId
            afterAccountId = last.accountId
            afterRoleId = last.roleId
        }
    }

    private suspend fun publishMemberFences(snapshotSession: SnapshotSession): Int {
        var afterTeamId = -1L
        var afterAccountId = -1L
        var published = 0
        while (true) {
            val page = snapshotSession.write {
                val lockedPage = teamRoleAssignmentRepository.findMemberFencePage(
                    afterTeamId,
                    afterAccountId,
                    PAGE_SIZE,
                )
                preferenceOutboxRepository.enqueueAll(
                    lockedPage.map { fence ->
                        TeamRoleEvents.memberAssignmentsDeleted(
                            fence.teamId,
                            fence.accountId,
                            fence.stateOccurredAt,
                        )
                    },
                )
                lockedPage
            }
            if (page.isEmpty()) return published
            published += page.size
            val last = page.last()
            afterTeamId = last.teamId
            afterAccountId = last.accountId
        }
    }

    private suspend fun publishGithubRepoSettings(snapshotSession: SnapshotSession): Int {
        var afterRepoId = 0L
        var published = 0
        while (true) {
            val page = snapshotSession.write {
                val lockedPage = preferenceRepository.findGithubRepoSettingPage(
                    afterRepoId,
                    PAGE_SIZE,
                )
                preferenceOutboxRepository.enqueueAll(
                    lockedPage.map { state ->
                        SettingEvents.githubRepoSettingState(
                            repoId = state.repoId,
                            settings = state.settings,
                            occurredAt = state.stateOccurredAt,
                            snapshot = true,
                        )
                    },
                )
                lockedPage
            }
            if (page.isEmpty()) return published
            published += page.size
            afterRepoId = page.last().repoId
        }
    }

    private suspend fun publishSettingStates(
        snapshotSession: SnapshotSession,
        resourceType: ResourceType,
        toEvent: (ResourceSettingState) -> PreferenceEvent,
    ): Int {
        var afterResourceId = 0L
        var published = 0
        while (true) {
            val page = snapshotSession.write {
                val lockedPage = preferenceRepository.findSettingStatePage(
                    resourceType,
                    afterResourceId,
                    PAGE_SIZE,
                )
                preferenceOutboxRepository.enqueueAll(lockedPage.map(toEvent))
                lockedPage
            }
            if (page.isEmpty()) return published
            published += page.size
            afterResourceId = page.last().resourceId
        }
    }

    private suspend fun publishChannelRolePolicies(snapshotSession: SnapshotSession): Int {
        var afterTeamId = -1L
        var afterChannelId = -1L
        var afterRoleId = -1L
        var published = 0
        while (true) {
            val page = snapshotSession.write {
                val lockedPage = channelRolePolicyRepository.findPolicyPage(
                    afterTeamId,
                    afterChannelId,
                    afterRoleId,
                    PAGE_SIZE,
                )
                preferenceOutboxRepository.enqueueAll(
                    lockedPage.map { policy ->
                        ChannelRolePolicyEvents.channelRolePolicyState(
                            teamId = policy.teamId,
                            channelId = policy.channelId,
                            roleId = policy.roleId,
                            permissions = policy.permissions,
                            occurredAt = policy.stateOccurredAt,
                            snapshot = true,
                        )
                    },
                )
                lockedPage
            }
            if (page.isEmpty()) return published
            published += page.size
            val last = page.last()
            afterTeamId = last.teamId
            afterChannelId = last.channelId
            afterRoleId = last.roleId
        }
    }

    private companion object {
        const val PAGE_SIZE = 500
        val TEAM_STATE_TOPICS = setOf(
            PreferenceTopics.CHANNEL_NOTIFICATION_TOPIC,
            PreferenceTopics.TEAM_ROLE_TOPIC,
            PreferenceTopics.GITHUB_REPO_SETTING_STATE_TOPIC,
        )
        val CHANNEL_ROLE_POLICY_TOPICS = setOf(PreferenceTopics.CHANNEL_ROLE_POLICY_STATE_TOPIC)
        val SETTING_STATE_TOPICS = setOf(
            PreferenceTopics.ACCOUNT_SETTING_STATE_TOPIC,
            PreferenceTopics.TEAM_SETTING_STATE_TOPIC,
            PreferenceTopics.TEXT_CHANNEL_SETTING_STATE_TOPIC,
            PreferenceTopics.VOICE_CHANNEL_SETTING_STATE_TOPIC,
        )
    }
}
