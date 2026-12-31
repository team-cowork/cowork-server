package com.cowork.preference.global.openapi

import com.cowork.preference.domain.access.effective.presentation.data.response.EffectivePermissionResponse
import com.cowork.preference.domain.access.permission.PermissionDecision
import com.cowork.preference.domain.access.permission.RolePermissionCatalogEntry
import com.cowork.preference.domain.access.permission.RolePermissionCatalogGroup
import com.cowork.preference.domain.accountrole.presentation.data.response.AccountRoleResponse
import com.cowork.preference.domain.projectrole.presentation.data.response.ProjectRoleMemberResponse
import com.cowork.preference.domain.projectrole.presentation.data.response.ProjectRoleResponse
import com.cowork.preference.domain.setting.model.SettingGroupDefinition
import com.cowork.preference.domain.setting.model.SettingMetadata
import com.cowork.preference.domain.webhook.presentation.data.request.UpdateWebhookRequest
import com.cowork.preference.domain.webhook.validation.WebhookInput
import org.vaxcer.openapi.OpenApiDocument
import org.vaxcer.web.http.StandardHttpStatus

internal typealias GatewaySchema = Map<String, Any?>

private val gatewaySchemaNames = mapOf(
    AccountRoleResponse::class to "AccountRole",
    ProjectRoleResponse::class to "ProjectRole",
    ProjectRoleMemberResponse::class to "MemberRole",
    RolePermissionCatalogGroup::class to "RolePermissionGroup",
    RolePermissionCatalogEntry::class to "RolePermission",
    EffectivePermissionResponse::class to "EffectivePermissions",
    EffectivePermissionResponse.Scope::class to "PermissionScope",
    PermissionDecision::class to "PermissionExplanation",
    SettingGroupDefinition::class to "SettingDefinitionGroup",
    SettingMetadata::class to "SettingDefinition",
)

private val gatewaySchemaRefs = gatewaySchemaNames.entries.associate { (model, name) ->
    schemaRef(requireNotNull(model.simpleName)) to schemaRef(name)
}

internal fun gatewayResponseData(schema: Map<*, *>): Map<*, *> {
    gatewaySchemaRefs[schema]?.let { return it }
    val items = schema["items"] as? Map<*, *> ?: return schema
    val publicItems = gatewaySchemaRefs[items] ?: return schema
    return schema + ("items" to publicItems)
}

internal fun OpenApiDocument.configureGatewaySchemas() {
    for ((model, publicName) in gatewaySchemaNames) {
        val generatedName = requireNotNull(model.simpleName)
        val generated =
            checkNotNull(this["components", "schemas", generatedName]) { "Missing generated schema $generatedName" }
        replace("components", "schemas", publicName, value = generated)
    }
    configureRoleSchemas()
    configureEffectivePermissionSchemas()
    configureSettingSchemas()
    configureWebhookSchema()
    configureResponseSchemas()
}

internal fun schemaRef(name: String): GatewaySchema = mapOf("\$ref" to "#/components/schemas/$name")

internal fun schemaDoc(description: String, example: Any? = null): GatewaySchema = if (example == null) {
    mapOf("description" to description)
} else {
    mapOf("description" to description, "examples" to listOf(example))
}

internal fun schemaObject(properties: Map<String, GatewaySchema>, required: List<String> = emptyList()): GatewaySchema =
    buildMap {
        put("type", "object")
        put("properties", properties)
        if (required.isNotEmpty()) put("required", required)
    }

internal fun OpenApiDocument.properties(name: String, vararg properties: Pair<String, GatewaySchema>) =
    schema(name, mapOf("properties" to mapOf(*properties)))

internal fun OpenApiDocument.removeUnreferencedModelSchemas() {
    val document = get() as Map<*, *>
    val components = document["components"] as Map<*, *>
    val schemas = components["schemas"] as Map<*, *>
    val candidates = (gatewaySchemaNames.keys + UpdateWebhookRequest::class).mapNotNull { it.simpleName }.toSet()
    val unreferenced = candidates.toMutableSet()

    fun visit(value: Any?) {
        when (value) {
            is Map<*, *> -> {
                val ref = value["\$ref"] as? String
                if (ref != null && ref.startsWith("#/components/schemas/")) {
                    val name = ref.removePrefix("#/components/schemas/").substringBefore('/')
                    if (unreferenced.remove(name)) visit(schemas[name])
                }
                value.values.forEach(::visit)
            }

            is List<*> -> value.forEach(::visit)
        }
    }

    document.filterKeys { it != "components" }.values.forEach(::visit)
    components.filterKeys { it != "schemas" }.values.forEach(::visit)
    schemas.filterKeys { it !in candidates }.values.forEach(::visit)
    unreferenced.forEach { remove("components", "schemas", it) }
}

internal val stringSchema = mapOf("type" to "string")
internal val booleanSchema = mapOf("type" to "boolean")
internal val integerSchema = mapOf("type" to "integer")
internal val integer64Schema = mapOf("type" to "integer", "format" to "int64")
internal val timestampSchema = mapOf("type" to "string", "format" to "date-time")

private fun OpenApiDocument.configureResponseSchemas() {
    val required = listOf("status", "code", "message")
    val error = mapOf(
        "status" to stringSchema + schemaDoc("HTTP 상태 코드와 이름", "400 BAD_REQUEST"),
        "code" to integerSchema + schemaDoc("HTTP 상태 코드"),
        "message" to stringSchema,
    )
    schema("ErrorResponse", schemaObject(error, required))
    val cooldown = mapOf(
        "type" to listOf("object", "null"),
        "properties" to mapOf(
            "reason" to stringSchema + ("enum" to listOf("MODE_CHANGE_COOLDOWN")),
            "retryAfterSeconds" to integerSchema,
            "nextAllowedAt" to timestampSchema,
        ),
    )
    schema("WebhookError", schemaObject(error + ("data" to cooldown), required))

    for (status in listOf(StandardHttpStatus.OK, StandardHttpStatus.CREATED)) {
        val properties = statusProperties(status) +
            ("message" to stringSchema + ("examples" to listOf(status.httpStatus.reason)))
        val name = if (status == StandardHttpStatus.OK) "Success" else "Success201"
        schema(name, schemaObject(properties, required))
    }
    for (status in listOf(
        StandardHttpStatus.BAD_REQUEST,
        StandardHttpStatus.UNAUTHORIZED,
        StandardHttpStatus.FORBIDDEN,
        StandardHttpStatus.NOT_FOUND,
        StandardHttpStatus.CONFLICT,
        StandardHttpStatus.TOO_MANY_REQUESTS,
        StandardHttpStatus.INTERNAL_SERVER_ERROR,
        StandardHttpStatus.SERVICE_UNAVAILABLE,
    )) {
        schema(
            "Error${status.httpStatus.code}",
            mapOf("allOf" to listOf(schemaRef("ErrorResponse"), schemaObject(statusProperties(status)))),
        )
    }
}

private fun statusProperties(status: StandardHttpStatus): Map<String, GatewaySchema> {
    val code = status.httpStatus.code
    return mapOf(
        "status" to stringSchema + ("enum" to listOf("$code ${status.name}")),
        "code" to integerSchema + ("enum" to listOf(code)),
    )
}

internal val webhookName = stringSchema + mapOf("minLength" to 1, "maxLength" to WebhookInput.MAX_NAME_LENGTH)
internal val webhookAvatar =
    mapOf("type" to listOf("string", "null"), "maxLength" to WebhookInput.MAX_AVATAR_URL_LENGTH)

private fun OpenApiDocument.configureWebhookSchema() {
    val nullableString = mapOf("type" to listOf("string", "null"))
    val properties = mapOf(
        "id" to integer64Schema,
        "executionId" to stringSchema + schemaDoc("수신 경로 식별자. 전용 API로 재발급. 관리 요청은 id 사용") + mapOf(
            "format" to "uuid",
            "pattern" to "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$",
            "readOnly" to true,
        ),
        "executionPath" to stringSchema + schemaDoc("수신 요청 경로. 서명과 경로 변경 없이 사용") + ("readOnly" to true),
        "channelId" to integer64Schema,
        "name" to webhookName,
        "avatarUrl" to webhookAvatar,
        "isActive" to booleanSchema + ("default" to true),
        "isSecure" to booleanSchema,
        "token" to nullableString + schemaDoc("비밀키 발급 시 반환. 같은 요청은 발급 후 24시간 미만에 재반환. 조회와 수정 시 null"),
        "createdBy" to integer64Schema,
        "createdAt" to timestampSchema,
        "updatedAt" to timestampSchema,
    )
    schema("Webhook", schemaObject(properties, properties.keys.toList()))
}
