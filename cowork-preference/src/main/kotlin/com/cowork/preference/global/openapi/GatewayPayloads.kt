package com.cowork.preference.global.openapi

import com.cowork.preference.domain.webhook.presentation.controller.WebhookController
import kotlin.reflect.KFunction
import kotlin.reflect.jvm.javaMethod

internal val KFunction<*>.operationId: String
    get() = "${requireNotNull(javaMethod).declaringClass.simpleName}.$name"

internal val webhookRequests = run {
    val nameAndAvatar = mapOf("name" to webhookName, "avatarUrl" to webhookAvatar)
    val createFields = nameAndAvatar + mapOf(
        "isActive" to booleanSchema + ("default" to true),
        "isSecure" to booleanSchema + ("default" to false),
    )

    fun closedObject(fields: Map<String, GatewaySchema>, vararg required: String) =
        schemaObject(fields, required.toList()) + ("additionalProperties" to false)

    mapOf(
        WebhookController::createWebhook.operationId to closedObject(createFields, "name"),
        WebhookController::updateWebhook.operationId to closedObject(nameAndAvatar + ("isActive" to booleanSchema)),
        WebhookController::changeSecurityMode.operationId to
            closedObject(mapOf("isSecure" to booleanSchema), "isSecure"),
    )
}
