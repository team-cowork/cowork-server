package com.cowork.preference.global.openapi

import com.cowork.preference.domain.setting.presentation.controller.PreferenceController
import com.cowork.preference.domain.webhook.presentation.controller.WebhookController
import org.vaxcer.core.Service
import org.vaxcer.openapi.OpenApiDocument
import org.vaxcer.openapi.OpenApiDocumentCustomizer

@Service
class PreferenceOpenApiCustomizer : OpenApiDocumentCustomizer {
    override fun customize(document: OpenApiDocument) {
        document.replace("servers", "0", "description", value = "Gateway")
        val bearer = document["components", "securitySchemes", "bearerAuth"]
        document.replace("components", "securitySchemes", "BearerAuth", value = bearer)
        document.remove("components", "securitySchemes", "bearerAuth")
        document.replace("components", "securitySchemes", "BearerAuth", "description", value = "cowork 액세스 토큰")
        document.replace("security", value = listOf(mapOf("BearerAuth" to emptyList<String>())))
        document.replace(
            "tags",
            value = tagDescriptions.map { (name, description) ->
                mapOf(
                    "name" to name,
                    "description" to description,
                )
            },
        )
        document.configureGatewayParameters()
        document.configureGatewaySchemas()
        for ((path, item) in document["paths"] as Map<*, *>) {
            if (path !is String || item !is Map<*, *>) continue
            for ((method, operation) in item) {
                if (method is String && operation is Map<*, *>) {
                    document.configureOperation(path, method, operation)
                }
            }
        }
        document.removeUnreferencedModelSchemas()
    }

    private fun OpenApiDocument.configureOperation(path: String, method: String, operation: Map<*, *>) {
        val id = operation["operationId"] as? String ?: return
        val tag = (operation["tags"] as? List<*>)?.firstOrNull()
        if (tag == "webhook") replace("paths", path, "servers", value = listOf(mapOf("url" to "/api/channel")))
        val parameters = operation["parameters"] as? List<*>
        if (parameters != null) {
            val updated = gatewayParametersFor(id, parameters)
            if (updated != parameters) replace("paths", path, method, "parameters", value = updated)
        }
        if ("requestBody" in operation) {
            replace("paths", path, method, "requestBody", "required", value = true)
        }
        webhookRequests[id]?.let { schema ->
            replace("paths", path, method, "requestBody", "content", "application/json", "schema", value = schema)
        }
        for ((status, response) in operation["responses"] as Map<*, *>) {
            if (status !is String || response !is Map<*, *>) continue
            if (status == "403" && id in catalogOperations) {
                remove("paths", path, method, "responses", status)
                continue
            }
            val schema = when (status) {
                "200", "201" -> {
                    val media = (response["content"] as? Map<*, *>)?.get("application/json") as? Map<*, *>
                    listResponseDescriptions[id]?.let { description ->
                        replace("paths", path, method, "responses", status, "description", value = description)
                    }
                    val data = if (id == WebhookController::getWebhooks.operationId) {
                        mapOf("type" to "array", "items" to schemaRef("Webhook"))
                    } else {
                        gatewayResponseData(media?.get("schema") as? Map<*, *> ?: continue)
                    }
                    successBody(status, data)
                }

                else -> {
                    if (response["content"] != null || tag == "account-role") continue
                    if (this["components", "schemas", "Error$status"] == null) continue
                    val error = schemaRef("Error$status")
                    if (tag == "webhook" &&
                        status != "401"
                    ) {
                        mapOf("allOf" to listOf(error, schemaRef("WebhookError")))
                    } else {
                        error
                    }
                }
            }
            replace("paths", path, method, "responses", status, "content", "application/json", "schema", value = schema)
        }
    }

    private fun successBody(status: String, data: Any): GatewaySchema {
        val envelope = schemaRef(if (status == "201") "Success201" else "Success")
        val body = mapOf("type" to "object", "required" to listOf("data"), "properties" to mapOf("data" to data))
        return mapOf("allOf" to listOf(envelope, body))
    }

    private val catalogOperations =
        setOf(
            PreferenceController::getRolePermissions.operationId,
            PreferenceController::getSettingDefinitions.operationId,
        )

    private val tagDescriptions = mapOf(
        "preference" to "리소스 설정",
        "account-role" to "전역 역할과 사용자 할당",
        "project-role" to "프로젝트 역할 관리",
        "notification" to "채널 알림 설정",
        "webhook" to "administrator 권한 또는 채널 접근과 channel_manage 권한 필요. 보관된 채널은 조회와 삭제만 가능",
    )
}
