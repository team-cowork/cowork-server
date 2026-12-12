package com.cowork.preference.domain.webhook.model

import com.cowork.preference.global.json.jsonMapper
import tools.jackson.databind.node.ObjectNode

data class NewWebhook(val name: String, val avatarUrl: String?, val isSecure: Boolean, val isActive: Boolean) {
    fun idempotencyPayload(): String = jsonMapper.createObjectNode()
        .put("name", name).put("avatarUrl", avatarUrl).put("isSecure", isSecure).put("isActive", isActive)
        .toString()
}
