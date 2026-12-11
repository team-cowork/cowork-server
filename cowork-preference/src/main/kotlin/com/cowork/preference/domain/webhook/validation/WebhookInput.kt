package com.cowork.preference.domain.webhook.validation

import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.model.NewWebhook
import com.cowork.preference.global.json.validationValue
import tools.jackson.databind.node.ObjectNode

object WebhookInput {
    internal const val MAX_IDEMPOTENCY_KEY_LENGTH = 128
    internal const val MAX_NAME_LENGTH = 100
    internal const val MAX_AVATAR_URL_LENGTH = 512

    fun create(body: ObjectNode): NewWebhook {
        allowed(body, setOf("name", "avatarUrl", "isSecure", "isActive"))
        return NewWebhook(
            name = name(body.get("name").validationValue()),
            avatarUrl = avatar(body.get("avatarUrl").validationValue()),
            isSecure = boolean(body, "isSecure", false),
            isActive = boolean(body, "isActive", true),
        )
    }

    fun securityMode(body: ObjectNode): Boolean {
        allowed(body, setOf("isSecure"))
        return body.get("isSecure")?.booleanValueOpt()?.orElse(null) ?: invalid("isSecure는 boolean이어야 합니다.")
    }

    fun idempotencyKey(value: String?): String =
        value?.takeIf { it.isNotBlank() && it.length <= MAX_IDEMPOTENCY_KEY_LENGTH }
            ?: invalid("${MAX_IDEMPOTENCY_KEY_LENGTH}자 이하의 Idempotency-Key가 필요합니다.")

    internal fun name(value: Any?): String =
        (value as? String)?.takeIf { it.isNotBlank() && it.length <= MAX_NAME_LENGTH }
            ?: invalid("웹훅 이름은 1자 이상 ${MAX_NAME_LENGTH}자 이하여야 합니다.")

    internal fun avatar(value: Any?): String? {
        if (value == null) return null
        return (value as? String)?.takeIf { it.length <= MAX_AVATAR_URL_LENGTH }
            ?: invalid("웹훅 아바타 주소는 ${MAX_AVATAR_URL_LENGTH}자 이하여야 합니다.")
    }

    private fun boolean(body: ObjectNode, key: String, default: Boolean): Boolean = if (!body.has(key)) {
        default
    } else {
        boolean(body.get(key).validationValue(), key)
    }

    internal fun boolean(value: Any?, key: String): Boolean = value as? Boolean ?: invalid("$key 값은 boolean이어야 합니다.")

    private fun allowed(body: ObjectNode, keys: Set<String>) {
        if (!keys.containsAll(body.propertyNames())) invalid("지원하지 않는 웹훅 설정입니다.")
    }

    private fun invalid(message: String): Nothing = throw WebhookRequestException(400, message)
}
