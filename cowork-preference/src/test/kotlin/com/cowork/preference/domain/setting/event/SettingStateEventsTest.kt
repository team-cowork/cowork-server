package com.cowork.preference.domain.setting.event

import com.cowork.preference.domain.setting.event.SettingEvents
import com.cowork.preference.global.json.jsonMapper
import com.cowork.preference.global.json.validationValue
import com.cowork.preference.global.messaging.event.PreferenceTopics
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.ObjectNode
import java.time.Instant

class SettingStateEventsTest {

    private val occurredAt = Instant.parse("2026-10-23T01:02:03Z")

    @Test
    fun `GitHub 설정 이벤트는 항목 기본값을 적용하지만 삭제는 null로 유지한다`() {
        val unset = SettingEvents.githubRepoSettingState(
            77L,
            jsonMapper.createObjectNode(),
            occurredAt,
            snapshot = true,
        )
        val disabled = SettingEvents.githubRepoSettingState(
            77L,
            jsonMapper.createObjectNode().put("label_auto_apply", false),
            occurredAt,
            snapshot = false,
        )
        val deleted = SettingEvents.githubRepoSettingState(77L, null, occurredAt, snapshot = false)

        assertEquals(
            jsonMapper.createObjectNode().put("label_auto_apply", true),
            (unset.payload.get("settings") as? ObjectNode),
        )
        assertEquals(
            jsonMapper.createObjectNode().put("label_auto_apply", false),
            (disabled.payload.get("settings") as? ObjectNode),
        )
        assertEquals("DELETE", deleted.payload.get("eventType")?.stringValue(null))
        assertNull(deleted.payload.get("settings").validationValue())
    }

    @Test
    fun `계정 설정 state는 알림 판단에 쓰는 값만 계정 키로 싣는다`() {
        val dndSchedule = jsonMapper.createObjectNode().put("enabled", true).put("start", "22:00").put("end", "08:00")
        val settings = jsonMapper.createObjectNode()
            .put("notification_level", "MENTIONS")
            .put("status", "DO_NOT_DISTURB")
            .put("status_expires_at", "2026-10-23T18:00:00+09:00")
            .put("timezone", "Asia/Seoul")
            .set("dnd_schedule", dndSchedule)
            .put("theme", "BLACK")

        val event = SettingEvents.accountSettingState(7L, settings, occurredAt, snapshot = false)

        assertEquals(PreferenceTopics.ACCOUNT_SETTING_STATE_TOPIC, event.topic)
        assertEquals("7", event.key)
        assertEquals(occurredAt, event.occurredAt)
        assertEquals(
            jsonMapper.createObjectNode()
                .put("eventType", "UPSERT")
                .put("occurredAt", occurredAt.toString())
                .put("schemaVersion", 1)
                .put("accountId", 7L)
                .put("notificationLevel", "MENTIONS")
                .put("status", "DO_NOT_DISTURB")
                .put("statusExpiresAt", "2026-10-23T09:00:00Z")
                .put("timezone", "Asia/Seoul")
                .set("dndSchedule", dndSchedule)
                .put("snapshot", false),
            event.payload,
        )
    }

    @Test
    fun `검증을 통과하지 않는 과거 계정 설정 값은 null로 보낸다`() {
        val settings = jsonMapper.createObjectNode()
            .put("notification_level", "LOUD")
            .put("status", "BUSY")
            .put("timezone", "Mars/Base")
            .set(
                "dnd_schedule",
                jsonMapper.createObjectNode().put("enabled", true).put("start", "25:00").put("end", "08:00"),
            )

        val payload = SettingEvents.accountSettingState(7L, settings, occurredAt, snapshot = true).payload

        assertNull(payload.get("notificationLevel").validationValue())
        assertNull(payload.get("status").validationValue())
        assertNull(payload.get("statusExpiresAt").validationValue())
        assertNull(payload.get("timezone").validationValue())
        assertNull(payload.get("dndSchedule").validationValue())
    }

    @Test
    fun `팀 설정 state는 기본 알림 수준을 팀 키로 싣는다`() {
        val event = SettingEvents.teamSettingState(
            3L,
            jsonMapper.createObjectNode().put("default_notification_level", "NONE").put("tag_spam_block", true),
            occurredAt,
            snapshot = true,
        )

        assertEquals(PreferenceTopics.TEAM_SETTING_STATE_TOPIC, event.topic)
        assertEquals("3", event.key)
        assertEquals("NONE", event.payload.get("defaultNotificationLevel")?.stringValue(null))
        assertEquals(true, event.payload.get("snapshot")?.booleanValueOpt()?.orElse(null))
        assertEquals(true, event.payload.get("tagSpamBlock")?.booleanValueOpt()?.orElse(null))
        assertNull(event.payload.get("tag_spam_block").validationValue())
    }

    @Test
    fun `팀 설정 state는 차단 값과 미설정 기본값을 스냅샷과 변경 이벤트에 싣는다`() {
        for (snapshot in listOf(false, true)) {
            val event = SettingEvents.teamSettingState(
                3L,
                jsonMapper.createObjectNode().put("agent_write_allowed", false),
                occurredAt,
                snapshot,
            )

            assertEquals(true, event.payload.get("agentAccessAllowed")?.booleanValueOpt()?.orElse(null))
            assertEquals(false, event.payload.get("agentWriteAllowed")?.booleanValueOpt()?.orElse(null))
        }
    }

    @Test
    fun `팀 설정 state는 예시가 있을 때만 닉네임 형식 안내를 켠다`() {
        val enabled = SettingEvents.teamSettingState(
            3L,
            jsonMapper.createObjectNode().put(
                "nickname_format_enforced",
                true,
            ).put("nickname_format_example", "홍길동 / 프론트엔드"),
            occurredAt,
            snapshot = false,
        )
        val missingExample = SettingEvents.teamSettingState(
            4L,
            jsonMapper.createObjectNode().put("nickname_format_enforced", true),
            occurredAt,
            snapshot = false,
        )

        assertEquals(true, enabled.payload.get("nicknameFormatEnforced")?.booleanValueOpt()?.orElse(null))
        assertEquals("홍길동 / 프론트엔드", enabled.payload.get("nicknameFormatExample")?.stringValue(null))
        assertEquals(false, missingExample.payload.get("nicknameFormatEnforced")?.booleanValueOpt()?.orElse(null))
        assertNull(missingExample.payload.get("nicknameFormatExample").validationValue())
    }

    @Test
    fun `텍스트 채널 설정 state는 슬로우 모드 간격을 채널 키로 싣고 없으면 0으로 보낸다`() {
        val enabled = SettingEvents.textChannelSettingState(
            11L,
            jsonMapper.createObjectNode().put("slowmode_seconds", 30),
            occurredAt,
            snapshot = false,
        )
        val unset = SettingEvents.textChannelSettingState(
            12L,
            jsonMapper.createObjectNode(),
            occurredAt,
            snapshot = true,
        )

        assertEquals(PreferenceTopics.TEXT_CHANNEL_SETTING_STATE_TOPIC, enabled.topic)
        assertEquals("11", enabled.key)
        assertEquals(30, enabled.payload.get("slowmodeSeconds")?.takeIf { it.isNumber }?.intValue())
        assertEquals(0, unset.payload.get("slowmodeSeconds")?.takeIf { it.isNumber }?.intValue())
    }

    @Test
    fun `음성 채널 설정 state는 범위를 벗어난 과거 값을 미설정으로 보낸다`() {
        val configured = SettingEvents.voiceChannelSettingState(
            21L,
            jsonMapper.createObjectNode().put("max_participants", 10).put("bitrate", 64_000),
            occurredAt,
            snapshot = false,
        )
        val invalid = SettingEvents.voiceChannelSettingState(
            22L,
            jsonMapper.createObjectNode().put("max_participants", 500).put("bitrate", 1),
            occurredAt,
            snapshot = true,
        )

        assertEquals(PreferenceTopics.VOICE_CHANNEL_SETTING_STATE_TOPIC, configured.topic)
        assertEquals("21", configured.key)
        assertEquals(10, configured.payload.get("maxParticipants")?.takeIf { it.isNumber }?.intValue())
        assertEquals(64_000, configured.payload.get("bitrate")?.takeIf { it.isNumber }?.intValue())
        assertEquals(0, invalid.payload.get("maxParticipants")?.takeIf { it.isNumber }?.intValue())
        assertNull(invalid.payload.get("bitrate").validationValue())
    }
}
