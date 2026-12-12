package com.cowork.preference.domain.projectrole.presentation.data.request

import com.cowork.preference.global.json.jsonMapper
import com.cowork.preference.global.validation.RoleName
import tools.jackson.databind.node.ObjectNode

data class CreateProjectRoleRequest(
    @field:RoleName val roleName: String,
    val permissions: ObjectNode,
    val priority: Int = 0,
) {
    companion object {
        fun from(body: ObjectNode?): CreateProjectRoleRequest {
            requireNotNull(body) { "Invalid JSON body" }
            val roleName = requireNotNull(body.get("roleName")?.takeUnless { it.isNull }) { "roleName is required" }
            require(roleName.isString) { "roleName은 문자열이어야 합니다." }
            val permissions = body.get("permissions")?.takeUnless { it.isNull }
            require(permissions == null || permissions is ObjectNode) { "permissions는 객체여야 합니다." }
            val priority = body.get("priority")?.takeUnless { it.isNull }
            require(priority == null || (priority.isIntegralNumber && priority.canConvertToInt())) {
                "priority는 정수여야 합니다."
            }
            return CreateProjectRoleRequest(
                roleName.stringValue(),
                permissions ?: jsonMapper.createObjectNode(),
                priority?.intValue() ?: 0,
            )
        }
    }
}
