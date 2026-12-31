package com.cowork.preference.domain.notification.event

import com.cowork.preference.domain.notification.model.ChannelNotificationPreference
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.messaging.event.PreferenceEventPayload.basePayload
import com.cowork.preference.global.messaging.event.PreferenceTopics
import kotlinx.serialization.json.put

object NotificationEvents {
    fun channelNotificationChanged(preference: ChannelNotificationPreference): PreferenceEvent {
        val occurredAt = preference.stateOccurredAt.toInstant()
        return PreferenceEvent(
            topic = PreferenceTopics.CHANNEL_NOTIFICATION_TOPIC,
            key = "${preference.accountId}:${preference.channelId}",
            payload = basePayload("UPSERT", occurredAt) {
                put("accountId", preference.accountId)
                put("channelId", preference.channelId)
                put("notification", preference.settings.notification)
                put("notificationLevel", preference.settings.notificationLevelName)
                put("mutedUntil", preference.settings.mutedUntil?.toString())
            },
            occurredAt = occurredAt,
        )
    }
}
