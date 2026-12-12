package com.cowork.preference.domain.notification.model

import com.cowork.preference.global.json.jsonMapper
import tools.jackson.databind.node.ObjectNode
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

    fun toJson(): ObjectNode = jsonMapper.createObjectNode()
        .put(NOTIFICATION, notification)
        .put(NOTIFICATION_LEVEL, notificationLevelName)
        .put(MUTED_UNTIL, mutedUntil?.toString())

    companion object {
        private const val NOTIFICATION = "notification"
        private const val NOTIFICATION_LEVEL = "notification_level"
        private const val MUTED_UNTIL = "muted_until"
        private const val DEFAULT_LEVEL = "DEFAULT"

        /**
         * PUT 전체 교체 요청을 저장 형태로 바꾼다. `notification_level`이 `notification`보다 우선하고,
         * 둘 다 없으면 `DEFAULT`로 저장한다.
         */
        fun fromRequest(raw: ObjectNode): ChannelNotificationSettings {
            val level = when {
                raw.has(NOTIFICATION_LEVEL) -> parseLevel(raw.get(NOTIFICATION_LEVEL).stringValue(null))

                raw.has(NOTIFICATION) -> {
                    val enabled = raw.get(NOTIFICATION)
                    require(enabled.isBoolean) { "$NOTIFICATION must be a boolean" }
                    if (enabled.booleanValue()) NotificationLevel.ALL else NotificationLevel.NONE
                }

                else -> null
            }
            val mutedUntil = raw.get(MUTED_UNTIL)?.takeUnless { it.isNull }?.let { value ->
                require(value.isString) { "$MUTED_UNTIL must be an ISO-8601 datetime string" }
                try {
                    Instant.parse(value.stringValue())
                } catch (_: DateTimeParseException) {
                    throw IllegalArgumentException(
                        "$MUTED_UNTIL must be a valid ISO-8601 datetime (e.g. 2026-04-19T12:00:00Z)",
                    )
                }
            }
            return ChannelNotificationSettings(level, mutedUntil)
        }

        fun fromStored(settings: ObjectNode): ChannelNotificationSettings {
            val stored = settings.get(NOTIFICATION_LEVEL)?.stringValue(null)
            val level = when (stored) {
                DEFAULT_LEVEL -> null

                else -> NotificationLevel.entries.firstOrNull { it.name == stored }
                    ?: if (settings.get(NOTIFICATION)?.booleanValue(true) == false) {
                        NotificationLevel.NONE
                    } else {
                        NotificationLevel.ALL
                    }
            }
            val mutedUntil = settings.get(MUTED_UNTIL)?.stringValue(null)?.let {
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
