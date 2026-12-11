package com.cowork.preference.global.openapi

import com.cowork.preference.domain.setting.presentation.controller.PreferenceController
import io.vaxcer.core.Service
import io.vaxcer.openapi.OpenApiDocument
import io.vaxcer.openapi.OpenApiDocumentCustomizer

@Service
class PreferenceOpenApiCustomizer : OpenApiDocumentCustomizer {
    override fun customize(document: OpenApiDocument) {
        // TODO(Codex, 2026-12-11T18:15:54Z) Replace these exclusions with configuration when vaxcer/vaxcer#37 ships.
        for (path in listOf("/health", "/health/live", "/health/ready", "/metrics")) {
            document.remove("paths", path)
        }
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
            val gatewayPath = publicSettingPaths[path] ?: path
            if (gatewayPath != path) {
                document.replace("paths", gatewayPath, value = item)
                document.remove("paths", path)
            }
            for ((method, operation) in item) {
                if (method is String && operation is Map<*, *>) {
                    document.configureOperation(gatewayPath, method, operation)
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
            val updated = gatewayParametersFor(path, id, parameters)
            if (updated != parameters) replace("paths", path, method, "parameters", value = updated)
        }
        val payload = gatewayPayloads[id]
        if (payload?.request != null) {
            replace("paths", path, method, "requestBody", "required", value = true)
            replace(
                "paths",
                path,
                method,
                "requestBody",
                "content",
                "application/json",
                "schema",
                value = payload.request,
            )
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
                    val data = payload?.data ?: media?.get("schema") ?: continue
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

    // Vaxcer requires one variable name per router segment. Keep the published setting URLs' {id} parameter. (Codex, 2026-12-11T18:19:20Z)
    private val publicSettingPaths = mapOf(
        "/preferences/account/{accountId}" to "/preferences/account/{id}",
        "/preferences/project/{projectId}" to "/preferences/project/{id}",
    )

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
