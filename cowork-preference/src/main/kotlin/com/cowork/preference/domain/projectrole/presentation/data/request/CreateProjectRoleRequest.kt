package com.cowork.preference.domain.projectrole.presentation.data.request

import com.cowork.preference.global.json.emptyJsonObject
import com.cowork.preference.global.json.integerOrNull
import com.cowork.preference.global.json.orNull
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.validation.RoleName
import kotlinx.serialization.json.JsonObject

data class CreateProjectRoleRequest(
    @field:RoleName val roleName: String,
    val permissions: JsonObject,
    val priority: Int = 0,
) {
    companion object {
        fun from(body: JsonObject?): CreateProjectRoleRequest {
            requireNotNull(body) { "Invalid JSON body" }
            val roleName = requireNotNull(body["roleName"].orNull()) { "roleName is required" }
                .let { requireNotNull(it.stringOrNull()) { "roleName은 문자열이어야 합니다." } }
            val permissions = body["permissions"].orNull()
            require(permissions == null || permissions is JsonObject) { "permissions는 객체여야 합니다." }
            val priority = body["priority"].orNull()?.let { value ->
                requireNotNull(value.integerOrNull()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }) {
                    "priority는 정수여야 합니다."
                }
            }
            return CreateProjectRoleRequest(
                roleName,
                permissions ?: emptyJsonObject,
                priority?.toInt() ?: 0,
            )
        }
    }
}
