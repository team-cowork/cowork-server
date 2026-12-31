package com.cowork.preference.domain.notification.model

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

class ChannelNotificationSettingsTest {
    @Test
    fun `과거 알림 수준을 알 수 없으면 저장된 알림 여부로 수준을 정한다`() {
        val disabled = buildJsonObject { put("notification", false) }
        val unknown = buildJsonObject {
            put("notification_level", "UNKNOWN")
            put("muted_until", "invalid")
        }
        assertEquals(
            ChannelNotificationSettings(NotificationLevel.NONE),
            ChannelNotificationSettings.fromStored(disabled),
        )
        assertEquals(
            ChannelNotificationSettings(NotificationLevel.ALL),
            ChannelNotificationSettings.fromStored(unknown),
        )
    }

    @Test
    fun `저장된 DEFAULT는 알림 여부보다 우선하고 음소거 시각은 유지한다`() {
        val mutedUntil = Instant.parse("2026-09-01T00:00:00Z")
        val saved = buildJsonObject {
            put("notification", false)
            put("notification_level", "DEFAULT")
            put("muted_until", mutedUntil.toString())
        }
        assertEquals(ChannelNotificationSettings(null, mutedUntil), ChannelNotificationSettings.fromStored(saved))
    }
}
