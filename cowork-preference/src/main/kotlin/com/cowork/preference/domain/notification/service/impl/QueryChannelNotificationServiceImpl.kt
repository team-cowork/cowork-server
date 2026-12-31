package com.cowork.preference.domain.notification.service.impl

import com.cowork.preference.domain.access.service.AccountOwnershipGuard
import com.cowork.preference.domain.access.service.ChannelAccessGuard
import com.cowork.preference.domain.notification.model.ChannelNotificationSettings
import com.cowork.preference.domain.notification.repository.NotificationRepository
import com.cowork.preference.domain.notification.service.QueryChannelNotificationService
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Service

@Service
class QueryChannelNotificationServiceImpl(
    private val channelAccessGuard: ChannelAccessGuard,
    private val notificationRepository: NotificationRepository,
) : QueryChannelNotificationService {
    override suspend fun execute(
        requester: RequesterContext,
        accountId: Long,
        channelId: Long,
    ): ChannelNotificationSettings {
        AccountOwnershipGuard.requireOwner(accountId, requester)
        channelAccessGuard.requireChannelAccess(channelId, accountId)
        return notificationRepository.findByAccountIdAndChannelId(accountId, channelId)?.settings
            ?: ChannelNotificationSettings()
    }
}
