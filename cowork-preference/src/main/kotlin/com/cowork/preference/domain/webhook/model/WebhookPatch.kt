package com.cowork.preference.domain.webhook.model

import com.cowork.preference.domain.webhook.entity.Webhook

data class WebhookPatch(
    val name: String?,
    val avatarUrl: String?,
    val avatarUrlProvided: Boolean,
    val isActive: Boolean?,
) {
    val isEmpty: Boolean get() = name == null && !avatarUrlProvided && isActive == null

    fun applyTo(webhook: Webhook): Webhook = webhook.copy(
        name = name ?: webhook.name,
        avatarUrl = if (avatarUrlProvided) avatarUrl else webhook.avatarUrl,
        isActive = isActive ?: webhook.isActive,
    )
}
