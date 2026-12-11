package com.cowork.preference.domain.webhook.presentation.data.request

import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.model.WebhookPatch
import com.cowork.preference.domain.webhook.validation.WebhookInput
import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonSetter

class UpdateWebhookRequest {
    private object Omitted

    @field:JsonSetter("name")
    private var name: Any? = Omitted

    @field:JsonSetter("avatarUrl")
    private var avatarUrl: Any? = Omitted

    @field:JsonSetter("isActive")
    private var isActive: Any? = Omitted

    @field:JsonAnySetter
    private val unknown = mutableMapOf<String, Any?>()

    fun toPatch(): WebhookPatch {
        if ("isSecure" in unknown) throw WebhookRequestException(400, "보안 모드는 전용 API에서 변경해야 합니다.")
        if (unknown.isNotEmpty()) throw WebhookRequestException(400, "지원하지 않는 웹훅 설정입니다.")
        return WebhookPatch(
            name = if (name === Omitted) null else WebhookInput.name(name),
            avatarUrl = if (avatarUrl === Omitted) null else WebhookInput.avatar(avatarUrl),
            avatarUrlProvided = avatarUrl !== Omitted,
            isActive = if (isActive === Omitted) null else WebhookInput.boolean(isActive, "isActive"),
        )
    }
}
