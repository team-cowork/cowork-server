package com.cowork.preference.domain.notification.model

import java.time.OffsetDateTime

data class ChannelNotificationPreference(
    val accountId: Long,
    val channelId: Long,
    val settings: ChannelNotificationSettings,
    val stateOccurredAt: OffsetDateTime,
)
