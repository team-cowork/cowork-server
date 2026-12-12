package com.cowork.preference.domain.notification.service

import com.cowork.preference.domain.notification.model.ChannelNotificationSettings
import com.cowork.preference.global.security.RequesterContext
import tools.jackson.databind.node.ObjectNode

interface UpdateChannelNotificationService {
    suspend fun execute(
        requester: RequesterContext,
        accountId: Long,
        channelId: Long,
        raw: ObjectNode?,
    ): ChannelNotificationSettings
}
