package com.cowork.preference.domain.accountrole.presentation.data.response

import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class AccountRoleResponse(val id: Long, val name: String, val permissions: JsonObject, val isDefault: Boolean) {
    companion object {
        fun from(role: AccountRoleDefinition) =
            AccountRoleResponse(role.id, role.name, role.permissions, role.isDefault)
    }
}
