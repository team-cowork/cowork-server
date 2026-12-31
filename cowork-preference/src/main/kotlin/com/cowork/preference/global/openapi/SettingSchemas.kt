package com.cowork.preference.global.openapi

import com.cowork.preference.domain.notification.model.NotificationLevel
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.model.SettingMetadata
import com.cowork.preference.domain.setting.model.SettingSchema
import org.vaxcer.openapi.OpenApiDocument

private const val EXAMPLE_TIMESTAMP = "2026-04-20T12:00:00Z"
private val notificationLevels = NotificationLevel.entries.map { it.name }

internal fun OpenApiDocument.configureSettingSchemas() {
    properties(
        "SettingDefinitionGroup",
        "settings" to schemaDoc("지원 항목이 없으면 빈 배열") + ("items" to schemaRef("SettingDefinition")),
    )
    val valueTypes =
        listOf(booleanSchema, integerSchema + ("format" to "int32"), stringSchema, mapOf("type" to "object"))
    properties(
        "SettingDefinition",
        "key" to schemaDoc("설정 조회와 수정에 사용하는 키", "label_auto_apply"),
        "title" to schemaDoc("설정 화면에 표시할 제목", "GitHub 라벨 자동 적용"),
        "description" to schemaDoc("설정의 의미와 사용 조건"),
        "type" to schemaDoc("JSON 타입. integer는 32비트", "boolean") + ("enum" to valueTypes.map { it.getValue("type") }),
        "defaultValue" to schemaDoc("설정 기본값. null이면 기본값 없음. null 입력 허용 여부는 nullable 참조", true) +
            ("anyOf" to valueTypes + mapOf("type" to "null")),
        "nullable" to schemaDoc("설정 수정 시 명시적인 null 입력을 허용하는지 여부", false),
    )
    schema(
        "SettingDefinition",
        mapOf("required" to listOf("key", "title", "description", "type", "defaultValue", "nullable")),
    )

    val publicNames = mapOf(
        ResourceType.ACCOUNT to "AccountSettings",
        ResourceType.TEAM to "TeamSettings",
        ResourceType.VOICE_CHANNEL to "VoiceChannelSettings",
        ResourceType.TEXT_CHANNEL to "TextChannelSettings",
    )
    for ((type, settings) in SettingSchema.definitions()) {
        val name = publicNames[type] ?: continue
        schema(name, schemaObject(settings.associate { it.key to settingProperty(it) }))
    }
    val time = stringSchema + ("pattern" to "^\\d{2}:\\d{2}$")
    val dnd = mapOf(
        "enabled" to booleanSchema + ("examples" to listOf(true)),
        "start" to time + ("examples" to listOf("22:00")),
        "end" to time + ("examples" to listOf("08:00")),
    )
    schema(
        "DndSchedule",
        schemaObject(dnd, dnd.keys.toList()) +
            schemaDoc("방해 금지 예약 전체 교체. start와 end는 timezone 기준. end가 start보다 이르면 자정을 넘김"),
    )
    val notification = mapOf(
        "notification" to booleanSchema +
            schemaDoc("조회 시 NONE 이외에는 true. 수정 시 true는 ALL, false는 NONE으로 저장. notification_level을 함께 보내면 무시", true),
        "notification_level" to stringSchema + mapOf("enum" to notificationLevels + "DEFAULT", "default" to "DEFAULT") +
            schemaDoc(
                "DEFAULT는 계정 notification_level, 팀 default_notification_level 순서로 상속. 두 알림 필드 생략 시 DEFAULT",
                "MENTIONS",
            ),
        "muted_until" to timestampSchema + mapOf("type" to listOf("string", "null"), "default" to null) +
            schemaDoc("음소거 종료 시각. null이면 음소거 해제", EXAMPLE_TIMESTAMP),
    )
    schema("NotificationSettings", schemaObject(notification))
    schema(
        "NotificationSettingsResponse",
        mapOf(
            "allOf" to
                listOf(
                    schemaRef("NotificationSettings"),
                    mapOf(
                        "type" to "object",
                        "required" to notification.keys.toList(),
                    ),
                ),
        ),
    )
}

private fun settingProperty(setting: SettingMetadata): GatewaySchema {
    if (setting.key == "dnd_schedule") return schemaRef("DndSchedule")
    val type = if (setting.nullable) listOf(setting.type, "null") else setting.type
    val property = buildMap {
        put("type", type)
        put("description", setting.description)
        setting.defaultValue?.let { put("default", it) }
    }
    val details = when (setting.key) {
        "status" -> schemaDoc("수동 상태. null이면 해제", "ONLINE") + ("enum" to listOf("ONLINE", "DO_NOT_DISTURB", null))

        "status_expires_at" -> schemaDoc("상태 자동 해제 시각. UTC 연도 1~9999 허용. null이면 자동 해제 없음", EXAMPLE_TIMESTAMP) +
            ("format" to "date-time")

        "marketing_email" -> mapOf("examples" to listOf(true))

        "theme" -> settingChoices("BLACK", "WHITE", "BLACK", null)

        "language" -> settingChoices("KO", "KO", "EN", null)

        "time_format" -> settingChoices("24H", "12H", "24H", null)

        "date_format" -> settingChoices(
            "YYYY_MM_DD",
            "YYYY_MM_DD",
            "MM_DD_YYYY",
            "DD_MM_YYYY",
            "YYYY_DD_MM",
            "DD_YYYY_MM",
            "MM_YYYY_DD",
            null,
        )

        "timezone" -> schemaDoc("IANA 시간대", "Asia/Seoul")

        "notification_level" -> schemaDoc("계정 기본 알림 수준", "ALL") + ("enum" to notificationLevels)

        "message_display" -> settingChoices("COZY", "COZY", "COMPACT")

        "enter_to_send" -> schemaDoc("Enter 키로 메시지 전송 여부", true)

        "tag_spam_block" -> schemaDoc("메시지당 10명 또는 60초당 20명 초과 멘션 차단. administrator 권한은 제외", false)

        "nickname_format_enforced" -> schemaDoc("가입 시 닉네임 형식 안내 여부. nickname_format_example 필요. 서버 형식 검증 없음", true)

        "nickname_format_example" -> schemaDoc("닉네임 형식 안내에 보여 줄 예시", "홍길동 / 프론트엔드") +
            mapOf("minLength" to 1, "pattern" to "\\S")

        "default_notification_level" -> schemaDoc("팀 채널의 기본 알림 수준", "MENTIONS") + ("enum" to notificationLevels)

        "bitrate" -> settingRange(8_000..128_000, "송신 비트레이트. 단위는 bps. 생략 시 클라이언트 기본값 사용", 64_000)

        "max_participants" -> settingRange(0..99, "동시 입장 최대 인원. 0이거나 생략하면 제한 없음", 20)

        "slowmode_seconds" -> settingRange(0..21_600, "사용자별 메시지 전송 간격. 단위는 초. 0은 해제", 0)

        else -> emptyMap()
    }
    return property + details
}

private fun settingChoices(example: String, vararg values: String?): GatewaySchema =
    mapOf("enum" to values.toList(), "examples" to listOf(example))

private fun settingRange(range: IntRange, description: String, example: Int): GatewaySchema =
    schemaDoc(description, example) + mapOf("minimum" to range.first, "maximum" to range.last)
