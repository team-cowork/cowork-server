package com.cowork.preference.domain.webhook.presentation.data.request

import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.model.WebhookPatch
import com.cowork.preference.domain.webhook.validation.WebhookInput
import com.cowork.preference.global.json.validationValue
import kotlinx.serialization.json.JsonObject

class UpdateWebhookRequest(private val body: JsonObject) {
    fun toPatch(): WebhookPatch {
        if ("isSecure" in body) throw WebhookRequestException(400, "보안 모드는 전용 API에서 변경해야 합니다.")
        if (!KEYS.containsAll(body.keys)) throw WebhookRequestException(400, "지원하지 않는 웹훅 설정입니다.")
        return WebhookPatch(
            name = if ("name" in body) WebhookInput.name(body["name"].validationValue()) else null,
            avatarUrl = WebhookInput.avatar(body["avatarUrl"].validationValue()),
            avatarUrlProvided = "avatarUrl" in body,
            isActive = if ("isActive" in body) {
                WebhookInput.boolean(body["isActive"].validationValue(), "isActive")
            } else {
                null
            },
        )
    }

    private companion object {
        val KEYS = setOf("name", "avatarUrl", "isActive")
    }
}
