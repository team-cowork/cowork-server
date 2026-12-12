package com.cowork.preference.global.openapi

import com.cowork.preference.domain.access.effective.presentation.controller.EffectivePermissionController
import com.cowork.preference.domain.accountrole.presentation.controller.AccountRoleController
import com.cowork.preference.domain.notification.presentation.controller.NotificationController
import com.cowork.preference.domain.projectrole.presentation.controller.ProjectRoleController
import com.cowork.preference.domain.setting.presentation.controller.PreferenceController
import com.cowork.preference.domain.webhook.presentation.controller.WebhookController
import com.cowork.preference.domain.webhook.validation.WebhookInput
import io.vaxcer.openapi.OpenApiDocument

private val idParameter = mapOf("schema" to integer64Schema)
private val positiveIdParameter = mapOf("schema" to integer64Schema + ("minimum" to 1))

// Some controllers accept strings to preserve their domain-specific validation and error responses. (Codex, 2026-12-11T18:15:54Z)
private val gatewayParameters = mapOf(
    PreferenceController::class.simpleName to mapOf(
        ("path" to "id") to parameterReference("ResourceId"),
    ),
    ProjectRoleController::class.simpleName to mapOf(
        ("path" to "projectId") to parameterReference("ProjectId"),
        ("path" to "roleName") to parameterReference("RoleName"),
        ("path" to "accountId") to idParameter,
    ),
    NotificationController::class.simpleName to mapOf(
        ("path" to "accountId") to idParameter,
        ("path" to "channelId") to idParameter,
    ),
    AccountRoleController::class.simpleName to mapOf(
        ("path" to "accountId") to positiveIdParameter,
        ("path" to "roleId") to positiveIdParameter,
    ),
    WebhookController::class.simpleName to mapOf(
        ("path" to "channelId") to positiveIdParameter,
        ("path" to "webhookId") to positiveIdParameter,
        ("header" to "Idempotency-Key") to mapOf(
            "required" to true,
            "schema" to
                mapOf("type" to "string", "minLength" to 1, "maxLength" to WebhookInput.MAX_IDEMPOTENCY_KEY_LENGTH),
        ),
    ),
    EffectivePermissionController::class.simpleName to mapOf(
        ("query" to "teamId") to positiveIdParameter,
        ("query" to "channelId") to positiveIdParameter,
        ("query" to "projectId") to positiveIdParameter,
        ("query" to "explain") to mapOf("schema" to mapOf("type" to "boolean", "default" to false)),
    ),
)

internal fun OpenApiDocument.configureGatewayParameters() {
    merge(
        "components",
        "parameters",
        fields = mapOf(
            "ResourceId" to pathParameter("id", "리소스 ID", integer64Schema),
            "ProjectId" to pathParameter("projectId", "프로젝트 ID", integer64Schema),
            "RoleName" to pathParameter("roleName", "역할 이름", mapOf("type" to "string")),
        ),
    )
}

internal fun gatewayParametersFor(path: String, operationId: String, parameters: List<*>): List<*> {
    val fields = gatewayParameters[operationId.substringBefore('.')] ?: return parameters
    return parameters.map { entry ->
        val parameter = entry as Map<*, *>
        val name = parameter["name"]
        val publicName = if (parameter["in"] == "path" && "{$name}" !in path && "{id}" in path) "id" else name
        val override = fields[parameter["in"] to publicName] ?: return@map parameter
        if ("\$ref" in override) override else parameter + override
    }
}

private fun pathParameter(name: String, description: String, schema: Map<String, String>) = mapOf(
    "name" to name,
    "in" to "path",
    "required" to true,
    "schema" to schema,
    "description" to description,
)

private fun parameterReference(name: String) = mapOf("\$ref" to "#/components/parameters/$name")
