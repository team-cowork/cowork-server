package com.cowork.preference.domain.notification.service.impl

import com.cowork.preference.domain.access.service.AccountOwnershipGuard
import com.cowork.preference.domain.access.service.ChannelAccessGuard
import com.cowork.preference.domain.notification.event.NotificationEvents
import com.cowork.preference.domain.notification.model.ChannelNotificationSettings
import com.cowork.preference.domain.notification.repository.NotificationRepository
import com.cowork.preference.domain.notification.service.UpdateChannelNotificationService
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class UpdateChannelNotificationServiceImpl(
    private val channelAccessGuard: ChannelAccessGuard,
    private val notificationRepository: NotificationRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : UpdateChannelNotificationService {
    override suspend fun execute(
        requester: RequesterContext,
        accountId: Long,
        channelId: Long,
        raw: ObjectNode?,
    ): ChannelNotificationSettings {
        AccountOwnershipGuard.requireOwner(accountId, requester)
        requireNotNull(raw) { "Invalid JSON body" }
        channelAccessGuard.requireChannelAccess(channelId, accountId)
        val settings = ChannelNotificationSettings.fromRequest(raw)
        preferenceTransactionManager.write {
            val preference = notificationRepository.save(accountId, channelId, settings)
            preferenceOutboxRepository.enqueue(NotificationEvents.channelNotificationChanged(preference))
        }
        return settings
    }
}
