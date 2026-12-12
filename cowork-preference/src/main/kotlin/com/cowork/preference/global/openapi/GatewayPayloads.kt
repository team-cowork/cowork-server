package com.cowork.preference.global.openapi

import com.cowork.preference.domain.accountrole.presentation.controller.AccountRoleController
import com.cowork.preference.domain.projectrole.presentation.controller.ProjectRoleController
import com.cowork.preference.domain.setting.presentation.controller.PreferenceController
import com.cowork.preference.domain.webhook.presentation.controller.WebhookController
import kotlin.reflect.KFunction
import kotlin.reflect.jvm.javaMethod

internal val KFunction<*>.operationId: String
    get() = "${requireNotNull(javaMethod).declaringClass.simpleName}.$name"

// A success @ApiResponse replaces the inferred list schema. Add its description after vaxcer reads the item type. (Codex, 2026-12-12T21:05:24Z)
internal val listResponseDescriptions = mapOf(
    AccountRoleController::getAccountRoles.operationId to "성공",
    AccountRoleController::getMyAccountRoles.operationId to "성공",
    AccountRoleController::getMemberAccountRoles.operationId to "성공",
    ProjectRoleController::getProjectRoles.operationId to "프로젝트 역할 목록",
    ProjectRoleController::getProjectMemberRoles.operationId to "프로젝트 멤버 역할 목록",
    PreferenceController::getRolePermissions.operationId to "그룹별 역할 권한 목록",
    PreferenceController::getSettingDefinitions.operationId to "리소스별 설정 항목 목록",
)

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
