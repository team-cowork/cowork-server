package com.cowork.preference.domain.notification.model

import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.orNull
import com.cowork.preference.global.json.stringOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * 계정의 채널별 알림 설정. `notification`은 `notification_level`에서 파생한 하위 호환 값이다.
 */
data class ChannelNotificationSettings(
    val notificationLevel: NotificationLevel? = null,
    val mutedUntil: Instant? = null,
) {
    val notification: Boolean get() = notificationLevel != NotificationLevel.NONE
    val notificationLevelName: String get() = notificationLevel?.name ?: DEFAULT_LEVEL

    fun toJson(): JsonObject = buildJsonObject {
        put(NOTIFICATION, notification)
        put(NOTIFICATION_LEVEL, notificationLevelName)
        put(MUTED_UNTIL, mutedUntil?.toString())
    }

    companion object {
        private const val NOTIFICATION = "notification"
        private const val NOTIFICATION_LEVEL = "notification_level"
        private const val MUTED_UNTIL = "muted_until"
        private const val DEFAULT_LEVEL = "DEFAULT"

        /**
         * PUT 전체 교체 요청을 저장 형태로 바꾼다. `notification_level`이 `notification`보다 우선하고,
         * 둘 다 없으면 `DEFAULT`로 저장한다.
         */
        fun fromRequest(raw: JsonObject): ChannelNotificationSettings {
            val level = when {
                NOTIFICATION_LEVEL in raw -> parseLevel(raw[NOTIFICATION_LEVEL].stringOrNull())

                NOTIFICATION in raw -> {
                    val enabled = raw[NOTIFICATION].booleanOrNull()
                    requireNotNull(enabled) { "$NOTIFICATION must be a boolean" }
                    if (enabled) NotificationLevel.ALL else NotificationLevel.NONE
                }

                else -> null
            }
            val mutedUntil = raw[MUTED_UNTIL].orNull()?.let { value ->
                val text = requireNotNull(value.stringOrNull()) { "$MUTED_UNTIL must be an ISO-8601 datetime string" }
                try {
                    Instant.parse(text)
                } catch (_: DateTimeParseException) {
                    throw IllegalArgumentException(
                        "$MUTED_UNTIL must be a valid ISO-8601 datetime (e.g. 2026-04-19T12:00:00Z)",
                    )
                }
            }
            return ChannelNotificationSettings(level, mutedUntil)
        }

        fun fromStored(settings: JsonObject): ChannelNotificationSettings {
            val stored = settings[NOTIFICATION_LEVEL].stringOrNull()
            val level = when (stored) {
                DEFAULT_LEVEL -> null

                else -> NotificationLevel.entries.firstOrNull { it.name == stored }
                    ?: if (settings[NOTIFICATION].booleanOrNull() == false) {
                        NotificationLevel.NONE
                    } else {
                        NotificationLevel.ALL
                    }
            }
            val mutedUntil = settings[MUTED_UNTIL].stringOrNull()?.let {
                runCatching { Instant.parse(it) }.getOrNull()
            }
            return ChannelNotificationSettings(level, mutedUntil)
        }

        private fun parseLevel(value: String?): NotificationLevel? {
            if (value == DEFAULT_LEVEL) return null
            return NotificationLevel.entries.firstOrNull { it.name == value }
                ?: throw IllegalArgumentException(
                    "$NOTIFICATION_LEVEL must be one of ${NotificationLevel.entries.map { it.name } + DEFAULT_LEVEL}",
                )
        }
    }
}
