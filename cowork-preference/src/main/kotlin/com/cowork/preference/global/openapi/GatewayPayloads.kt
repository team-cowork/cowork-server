package com.cowork.preference.global.openapi

import com.cowork.preference.domain.access.effective.presentation.controller.EffectivePermissionController
import com.cowork.preference.domain.accountrole.presentation.controller.AccountRoleController
import com.cowork.preference.domain.notification.presentation.controller.NotificationController
import com.cowork.preference.domain.projectrole.presentation.controller.ProjectRoleController
import com.cowork.preference.domain.setting.presentation.controller.PreferenceController
import com.cowork.preference.domain.webhook.presentation.controller.WebhookController
import kotlin.reflect.KFunction
import kotlin.reflect.jvm.javaMethod

internal data class GatewayPayload(val data: GatewaySchema?, val request: GatewaySchema? = null)

internal val KFunction<*>.operationId: String
    get() = "${requireNotNull(javaMethod).declaringClass.simpleName}.$name"

internal val gatewayPayloads = buildMap {
    fun bind(handler: KFunction<*>, data: GatewaySchema?, request: GatewaySchema? = null) {
        put(handler.operationId, GatewayPayload(data, request))
    }

    fun settings(query: KFunction<*>, update: KFunction<*>, schema: GatewaySchema) {
        bind(query, schema)
        bind(update, schema, schema)
    }

    val accountRole = schemaRef("AccountRole")
    val accountRoleRequest = schemaRef("AccountRoleRequest")
    bind(AccountRoleController::getAccountRoles, arrayOfItems(accountRole))
    bind(AccountRoleController::getMyAccountRoles, arrayOfItems(integer64Schema))
    bind(AccountRoleController::getMemberAccountRoles, arrayOfItems(integer64Schema))
    bind(AccountRoleController::createAccountRole, accountRole, accountRoleRequest)
    bind(AccountRoleController::updateAccountRole, accountRole, accountRoleRequest)

    val projectRole = schemaRef("ProjectRole")
    bind(ProjectRoleController::getProjectRoles, arrayOfItems(projectRole))
    bind(ProjectRoleController::createProjectRole, projectRole, schemaRef("CreateRoleRequest"))
    bind(ProjectRoleController::getProjectMemberRoles, arrayOfItems(schemaRef("MemberRole")))
    bind(ProjectRoleController::assignProjectRole, null, schemaRef("AssignRoleRequest"))
    bind(EffectivePermissionController::getMyPermissions, schemaRef("EffectivePermissions"))
    bind(PreferenceController::getRolePermissions, arrayOfItems(schemaRef("RolePermissionGroup")))
    bind(PreferenceController::getSettingDefinitions, arrayOfItems(schemaRef("SettingDefinitionGroup")))

    settings(
        PreferenceController::getAccountSettings,
        PreferenceController::updateAccountSettings,
        schemaRef("AccountSettings"),
    )
    settings(PreferenceController::getTeamSettings, PreferenceController::updateTeamSettings, schemaRef("TeamSettings"))
    settings(
        PreferenceController::getProjectSettings,
        PreferenceController::updateProjectSettings,
        mapOf("type" to "object"),
    )
    settings(
        PreferenceController::getTextChannelSettings,
        PreferenceController::updateTextChannelSettings,
        schemaRef("TextChannelSettings"),
    )
    settings(
        PreferenceController::getVoiceChannelSettings,
        PreferenceController::updateVoiceChannelSettings,
        schemaRef("VoiceChannelSettings"),
    )

    val notification = schemaRef("NotificationSettingsResponse")
    bind(NotificationController::getNotification, notification)
    bind(NotificationController::updateNotification, notification, schemaRef("NotificationSettings"))

    val webhook = schemaRef("Webhook")
    val nameAndAvatar = mapOf(
        "name" to webhookName,
        "avatarUrl" to webhookAvatar,
    )
    val createFields = nameAndAvatar + mapOf(
        "isActive" to booleanSchema + ("default" to true),
        "isSecure" to booleanSchema + ("default" to false),
    )
    fun closedObject(fields: Map<String, GatewaySchema>, vararg required: String) =
        schemaObject(fields, required.toList()) + ("additionalProperties" to false)

    bind(WebhookController::getWebhooks, arrayOfItems(webhook))
    bind(WebhookController::createWebhook, webhook, closedObject(createFields, "name"))
    bind(WebhookController::updateWebhook, webhook, closedObject(nameAndAvatar + ("isActive" to booleanSchema)))
    bind(WebhookController::changeSecurityMode, webhook, closedObject(mapOf("isSecure" to booleanSchema), "isSecure"))
    bind(WebhookController::rotateExecutionId, webhook)
}

private fun arrayOfItems(items: GatewaySchema): GatewaySchema = mapOf("type" to "array", "items" to items)
