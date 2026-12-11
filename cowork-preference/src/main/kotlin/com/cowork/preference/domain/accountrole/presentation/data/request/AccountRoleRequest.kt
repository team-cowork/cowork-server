package com.cowork.preference.domain.accountrole.presentation.data.request

import com.cowork.preference.global.validation.RoleName
import tools.jackson.databind.node.ObjectNode

data class AccountRoleRequest(
    @field:RoleName(message = "역할 이름은 1자 이상 50자 이하여야 합니다.") val name: String,
    val permissions: ObjectNode,
) {
    companion object {
        fun from(body: ObjectNode?): AccountRoleRequest {
            requireNotNull(body) { "JSON 요청 본문이 필요합니다." }
            val name = body.get("name")?.stringValue(null) ?: throw IllegalArgumentException("역할 이름이 필요합니다.")
            val permissions =
                body.get("permissions") as? ObjectNode ?: throw IllegalArgumentException("역할 권한이 필요합니다.")
            return AccountRoleRequest(name, permissions)
        }
    }
}
