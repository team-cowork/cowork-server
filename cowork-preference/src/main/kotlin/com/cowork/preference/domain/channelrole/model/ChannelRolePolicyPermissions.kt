package com.cowork.preference.domain.channelrole.model

import com.cowork.preference.domain.access.permission.PermissionKeys
import com.cowork.preference.global.json.booleanOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/**
 * 채널별 역할 권한 덮어쓰기. 키가 있으면 명시적 허용(`true`)·거부(`false`)이고, 키가 없으면 역할 기본 권한을 따른다.
 */
object ChannelRolePolicyPermissions {

    fun canonicalize(permissions: JsonObject): JsonObject {
        require(permissions.isNotEmpty()) { "permissions must contain at least one key" }
        permissions.forEach { (key, value) ->
            require(key in PermissionKeys.CHANNEL_SCOPED) { "permissions.$key is not a channel permission" }
            require(value.booleanOrNull() != null) { "permissions.$key must be boolean" }
        }
        return buildJsonObject {
            PermissionKeys.CHANNEL_SCOPED.forEach { key -> permissions[key]?.let { put(key, it) } }
        }
    }
}
