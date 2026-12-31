package com.cowork.preference.domain.teamrole.model

import com.cowork.preference.domain.access.permission.PermissionKeys
import com.cowork.preference.global.json.booleanOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 팀 역할의 기본 권한. 모든 키를 boolean으로 채운 전체 상태이며 누락된 키는 `false`다.
 */
object TeamRolePermissions {

    fun everyone(): Map<String, Boolean> = canonicalize(
        mapOf(
            PermissionKeys.MESSAGE_READ to true,
            PermissionKeys.VOICE_CONNECT to true,
            PermissionKeys.PROJECT_READ to true,
            PermissionKeys.PROJECT_BOARD_READ to true,
            PermissionKeys.CALENDAR_EVENT_CREATE to true,
            PermissionKeys.USE_APPLETS to true,
        ),
    )

    fun fromRequest(permissions: JsonObject): Map<String, Boolean> = permissions.entries.associate { (key, value) ->
        require(key in PermissionKeys.ROLE_SCOPED) { "role.permissions.$key is not a role permission" }
        key to requireNotNull(value.booleanOrNull()) { "role.permissions.$key must be boolean" }
    }

    fun canonicalize(permissions: Map<String, Boolean>): Map<String, Boolean> =
        PermissionKeys.ROLE_SCOPED.associateWith { permissions[it] ?: false }

    fun merge(current: Map<String, Boolean>, changes: Map<String, Boolean>): Map<String, Boolean> =
        canonicalize(current + changes)

    fun fromStored(json: JsonObject?): Map<String, Boolean> =
        PermissionKeys.ROLE_SCOPED.associateWith { json?.get(it).booleanOrNull() ?: false }

    fun toJson(permissions: Map<String, Boolean>): JsonObject =
        JsonObject(canonicalize(permissions).mapValues { JsonPrimitive(it.value) })
}
