package com.cowork.preference.domain.notification.repository

import com.cowork.preference.domain.notification.model.ChannelNotificationPreference
import com.cowork.preference.domain.notification.model.ChannelNotificationSettings

interface NotificationRepository {
    suspend fun findByAccountIdAndChannelId(accountId: Long, channelId: Long): ChannelNotificationPreference?

    suspend fun save(
        accountId: Long,
        channelId: Long,
        settings: ChannelNotificationSettings,
    ): ChannelNotificationPreference

    suspend fun findPageForShare(
        afterAccountId: Long,
        afterChannelId: Long,
        limit: Int,
    ): List<ChannelNotificationPreference>
}
