package com.cowork.preference.domain.notification.service

import com.cowork.preference.domain.notification.model.ChannelNotificationSettings
import com.cowork.preference.global.security.RequesterContext

interface QueryChannelNotificationService {
    suspend fun execute(requester: RequesterContext, accountId: Long, channelId: Long): ChannelNotificationSettings
}
