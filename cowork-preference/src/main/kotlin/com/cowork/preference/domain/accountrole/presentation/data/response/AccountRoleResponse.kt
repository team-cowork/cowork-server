package com.cowork.preference.domain.accountrole.presentation.data.response

import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import com.fasterxml.jackson.annotation.JsonProperty
import tools.jackson.databind.node.ObjectNode

data class AccountRoleResponse(
    val id: Long,
    val name: String,
    val permissions: ObjectNode,
    @get:JsonProperty("isDefault") val isDefault: Boolean,
) {
    companion object {
        fun from(role: AccountRoleDefinition) =
            AccountRoleResponse(role.id, role.name, role.permissions, role.isDefault)
    }
}
