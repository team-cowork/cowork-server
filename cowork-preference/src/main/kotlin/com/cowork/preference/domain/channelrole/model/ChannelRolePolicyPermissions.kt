package com.cowork.preference.domain.channelrole.model

import com.cowork.preference.domain.access.permission.PermissionKeys
import com.cowork.preference.global.json.jsonMapper
import tools.jackson.databind.node.ObjectNode

/**
 * 채널별 역할 권한 덮어쓰기. 키가 있으면 명시적 허용(`true`)·거부(`false`)이고, 키가 없으면 역할 기본 권한을 따른다.
 */
object ChannelRolePolicyPermissions {

    fun canonicalize(permissions: ObjectNode): ObjectNode {
        require(!permissions.isEmpty) { "permissions must contain at least one key" }
        permissions.properties().forEach { (key, value) ->
            require(key in PermissionKeys.CHANNEL_SCOPED) { "permissions.$key is not a channel permission" }
            require(value.isBoolean) { "permissions.$key must be boolean" }
        }
        return jsonMapper.createObjectNode().apply {
            PermissionKeys.CHANNEL_SCOPED.forEach { key -> permissions.get(key)?.let { set(key, it) } }
        }
    }
}
