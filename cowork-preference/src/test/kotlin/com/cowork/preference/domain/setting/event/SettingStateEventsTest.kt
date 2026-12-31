package com.cowork.preference.domain.setting.event

import com.cowork.preference.domain.setting.event.SettingEvents
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.emptyJsonObject
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.json.validationValue
import com.cowork.preference.global.json.wholeIntOrNull
import com.cowork.preference.global.messaging.event.PreferenceTopics
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant

class SettingStateEventsTest {

    private val occurredAt = Instant.parse("2026-10-23T01:02:03Z")

    @Test
    fun `GitHub 설정 이벤트는 항목 기본값을 적용하지만 삭제는 null로 유지한다`() {
        val unset = SettingEvents.githubRepoSettingState(
            77L,
            emptyJsonObject,
            occurredAt,
            snapshot = true,
        )
        val disabled = SettingEvents.githubRepoSettingState(
            77L,
            buildJsonObject { put("label_auto_apply", false) },
            occurredAt,
            snapshot = false,
        )
        val deleted = SettingEvents.githubRepoSettingState(77L, null, occurredAt, snapshot = false)

        assertEquals(
            buildJsonObject { put("label_auto_apply", true) },
            (unset.payload["settings"] as? JsonObject),
        )
        assertEquals(
            buildJsonObject { put("label_auto_apply", false) },
            (disabled.payload["settings"] as? JsonObject),
        )
        assertEquals("DELETE", deleted.payload["eventType"].stringOrNull())
        assertNull(deleted.payload["settings"].validationValue())
    }

    @Test
    fun `계정 설정 state는 알림 판단에 쓰는 값만 계정 키로 싣는다`() {
        val dndSchedule = buildJsonObject {
            put("enabled", true)
            put("start", "22:00")
            put("end", "08:00")
        }
        val settings = buildJsonObject {
            put("notification_level", "MENTIONS")
            put("status", "DO_NOT_DISTURB")
            put("status_expires_at", "2026-10-23T18:00:00+09:00")
            put("timezone", "Asia/Seoul")
            put("dnd_schedule", dndSchedule)
            put("theme", "BLACK")
        }

        val event = SettingEvents.accountSettingState(7L, settings, occurredAt, snapshot = false)

        assertEquals(PreferenceTopics.ACCOUNT_SETTING_STATE_TOPIC, event.topic)
        assertEquals("7", event.key)
        assertEquals(occurredAt, event.occurredAt)
        assertEquals(
            buildJsonObject {
                put("eventType", "UPSERT")
                put("occurredAt", occurredAt.toString())
                put("schemaVersion", 1)
                put("accountId", 7L)
                put("notificationLevel", "MENTIONS")
                put("status", "DO_NOT_DISTURB")
                put("statusExpiresAt", "2026-10-23T09:00:00Z")
                put("timezone", "Asia/Seoul")
                put("dndSchedule", dndSchedule)
                put("snapshot", false)
            },
            event.payload,
        )
    }

    @Test
    fun `검증을 통과하지 않는 과거 계정 설정 값은 null로 보낸다`() {
        val settings = buildJsonObject {
            put("notification_level", "LOUD")
            put("status", "BUSY")
            put("timezone", "Mars/Base")
            putJsonObject("dnd_schedule") {
                put("enabled", true)
                put("start", "25:00")
                put("end", "08:00")
            }
        }

        val payload = SettingEvents.accountSettingState(7L, settings, occurredAt, snapshot = true).payload

        assertNull(payload["notificationLevel"].validationValue())
        assertNull(payload["status"].validationValue())
        assertNull(payload["statusExpiresAt"].validationValue())
        assertNull(payload["timezone"].validationValue())
        assertNull(payload["dndSchedule"].validationValue())
    }

    @Test
    fun `팀 설정 state는 기본 알림 수준을 팀 키로 싣는다`() {
        val event = SettingEvents.teamSettingState(
            3L,
            buildJsonObject {
                put("default_notification_level", "NONE")
                put("tag_spam_block", true)
            },
            occurredAt,
            snapshot = true,
        )

        assertEquals(PreferenceTopics.TEAM_SETTING_STATE_TOPIC, event.topic)
        assertEquals("3", event.key)
        assertEquals("NONE", event.payload["defaultNotificationLevel"].stringOrNull())
        assertEquals(true, event.payload["snapshot"].booleanOrNull())
        assertEquals(true, event.payload["tagSpamBlock"].booleanOrNull())
        assertNull(event.payload["tag_spam_block"].validationValue())
    }

    @Test
    fun `팀 설정 state는 차단 값과 미설정 기본값을 스냅샷과 변경 이벤트에 싣는다`() {
        for (snapshot in listOf(false, true)) {
            val event = SettingEvents.teamSettingState(
                3L,
                buildJsonObject { put("agent_write_allowed", false) },
                occurredAt,
                snapshot,
            )

            assertEquals(true, event.payload["agentAccessAllowed"].booleanOrNull())
            assertEquals(false, event.payload["agentWriteAllowed"].booleanOrNull())
        }
    }

    @Test
    fun `팀 설정 state는 예시가 있을 때만 닉네임 형식 안내를 켠다`() {
        val enabled = SettingEvents.teamSettingState(
            3L,
            buildJsonObject {
                put("nickname_format_enforced", true)
                put("nickname_format_example", "홍길동 / 프론트엔드")
            },
            occurredAt,
            snapshot = false,
        )
        val missingExample = SettingEvents.teamSettingState(
            4L,
            buildJsonObject { put("nickname_format_enforced", true) },
            occurredAt,
            snapshot = false,
        )

        assertEquals(true, enabled.payload["nicknameFormatEnforced"].booleanOrNull())
        assertEquals("홍길동 / 프론트엔드", enabled.payload["nicknameFormatExample"].stringOrNull())
        assertEquals(false, missingExample.payload["nicknameFormatEnforced"].booleanOrNull())
        assertNull(missingExample.payload["nicknameFormatExample"].validationValue())
    }

    @Test
    fun `텍스트 채널 설정 state는 슬로우 모드 간격을 채널 키로 싣고 없으면 0으로 보낸다`() {
        val enabled = SettingEvents.textChannelSettingState(
            11L,
            buildJsonObject { put("slowmode_seconds", 30) },
            occurredAt,
            snapshot = false,
        )
        val unset = SettingEvents.textChannelSettingState(
            12L,
            emptyJsonObject,
            occurredAt,
            snapshot = true,
        )

        assertEquals(PreferenceTopics.TEXT_CHANNEL_SETTING_STATE_TOPIC, enabled.topic)
        assertEquals("11", enabled.key)
        assertEquals(30, enabled.payload["slowmodeSeconds"].wholeIntOrNull())
        assertEquals(0, unset.payload["slowmodeSeconds"].wholeIntOrNull())
    }

    @Test
    fun `음성 채널 설정 state는 범위를 벗어난 과거 값을 미설정으로 보낸다`() {
        val configured = SettingEvents.voiceChannelSettingState(
            21L,
            buildJsonObject {
                put("max_participants", 10)
                put("bitrate", 64_000)
            },
            occurredAt,
            snapshot = false,
        )
        val invalid = SettingEvents.voiceChannelSettingState(
            22L,
            buildJsonObject {
                put("max_participants", 500)
                put("bitrate", 1)
            },
            occurredAt,
            snapshot = true,
        )

        assertEquals(PreferenceTopics.VOICE_CHANNEL_SETTING_STATE_TOPIC, configured.topic)
        assertEquals("21", configured.key)
        assertEquals(10, configured.payload["maxParticipants"].wholeIntOrNull())
        assertEquals(64_000, configured.payload["bitrate"].wholeIntOrNull())
        assertEquals(0, invalid.payload["maxParticipants"].wholeIntOrNull())
        assertNull(invalid.payload["bitrate"].validationValue())
    }
}
