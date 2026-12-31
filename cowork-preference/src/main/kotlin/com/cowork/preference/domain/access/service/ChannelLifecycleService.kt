package com.cowork.preference.domain.access.service

import com.cowork.preference.domain.access.projection.channel.model.ChannelLifecycleEvent
import com.cowork.preference.domain.access.projection.channel.repository.ChannelLifecycleProjectionRepository
import com.cowork.preference.domain.channelrole.event.ChannelRolePolicyEvents
import com.cowork.preference.domain.channelrole.repository.ChannelAccessStateRepository
import com.cowork.preference.domain.channelrole.repository.ChannelRolePolicyRepository
import com.cowork.preference.domain.webhook.event.WebhookEvents
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import org.vaxcer.core.Service

@Service
class ChannelLifecycleService(
    private val channelLifecycleProjectionRepository: ChannelLifecycleProjectionRepository,
    private val channelRolePolicyRepository: ChannelRolePolicyRepository,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
    private val initialResourceAccessService: InitialResourceAccessService,
    private val channelAccessStateRepository: ChannelAccessStateRepository,
    private val webhookRepository: WebhookRepository? = null,
) {
    /**
     * 채널 삭제 fence 반영과 역할 정책 정리를 호출자의 transaction 안에서 함께 적용한다. projection row 갱신이
     * policy command와 같은 row lock을 잡으므로 먼저 commit된 정책도 이 정리 대상에 포함된다.
     */
    internal suspend fun apply(event: ChannelLifecycleEvent) {
        val applied = channelLifecycleProjectionRepository.apply(event)
        if (event.deleted || event.initialRolePolicySeed != null) {
            channelLifecycleProjectionRepository.findForUpdate(event.channelId)?.let { current ->
                initialResourceAccessService.channel(event, current)
            }
        }
        // A deleted channel denies every permission, so its remaining policies need no separate recomputation.
        if (applied ||
            event.initialRolePolicySeed != null
        ) {
            channelAccessStateRepository.refreshChannel(event.channelId)
        }
        if (!applied || !event.deleted) return
        webhookRepository?.deleteChannel(event.channelId)?.let { deleted ->
            preferenceOutboxRepository.enqueueAll(
                deleted.map {
                    WebhookEvents.webhookState(it, snapshot = false)
                },
            )
        }
        val teamId = event.teamId ?: return
        val tombstones = channelRolePolicyRepository.findPoliciesByChannel(
            teamId,
            event.channelId,
        ).map { policy ->
            channelRolePolicyRepository.deletePolicy(policy.teamId, policy.channelId, policy.roleId)
        }
        preferenceOutboxRepository.enqueueAll(
            tombstones.map { tombstone ->
                ChannelRolePolicyEvents.channelRolePolicyState(
                    teamId = tombstone.teamId,
                    channelId = tombstone.channelId,
                    roleId = tombstone.roleId,
                    permissions = null,
                    occurredAt = tombstone.stateOccurredAt,
                    snapshot = false,
                )
            },
        )
    }
}
