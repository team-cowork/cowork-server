package com.cowork.preference.domain.webhook.service

import com.cowork.preference.domain.access.exception.ProjectionNotReadyException
import com.cowork.preference.domain.access.permission.RolePermissionChannelType.TEXT
import com.cowork.preference.domain.access.projection.channel.repository.ChannelLifecycleProjectionRepository
import com.cowork.preference.domain.access.service.ChannelAccessGuard
import com.cowork.preference.domain.webhook.entity.Webhook
import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Component
import org.vaxcer.core.Qualifier

@Component
class WebhookAccess(
    private val channelAccessGuard: ChannelAccessGuard,
    private val channelLifecycleProjectionRepository: ChannelLifecycleProjectionRepository,
    private val webhookRepository: WebhookRepository,
    @Qualifier("channelReadiness") private val readiness: ProjectionReadinessView,
) {
    suspend fun authorize(channelId: Long, requester: RequesterContext) {
        if (!readiness.isReady) {
            throw ProjectionNotReadyException(
                "webhook ownership migration or channel projection is not ready",
            )
        }
        channelAccessGuard.requireSettingsManager(channelId, requester)
    }

    /** 조회와 삭제는 보관된 채널에서도 허용하고, 그 밖의 변경은 [writable]로 보관 여부를 확인한다. */
    suspend fun requireTextChannel(channelId: Long, lock: Boolean = true, writable: Boolean = true) {
        val channel = if (lock) {
            channelLifecycleProjectionRepository.findForUpdate(
                channelId,
            )
        } else {
            channelLifecycleProjectionRepository.findById(channelId)
        }
        if (channel == null || channel.deleted) throw WebhookRequestException(404, "채널을 찾을 수 없습니다.")
        if (channel.channelType != "TEXT") throw WebhookRequestException(400, "TEXT 채널에서만 웹훅을 사용할 수 있습니다.")
        if (writable && channel.archived) throw WebhookRequestException(409, "보관된 채널의 웹훅은 변경할 수 없습니다.")
    }

    suspend fun requireWebhook(channelId: Long, webhookId: Long): Webhook =
        webhookRepository.findByIdForUpdate(webhookId)?.takeIf { it.channelId == channelId && !it.deleted }
            ?: throw WebhookRequestException(404, "웹훅을 찾을 수 없습니다.")
}
