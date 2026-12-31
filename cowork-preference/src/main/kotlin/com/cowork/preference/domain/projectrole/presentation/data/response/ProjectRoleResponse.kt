package com.cowork.preference.domain.projectrole.presentation.data.response

import com.cowork.preference.domain.projectrole.model.ProjectRoleDefinition
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class ProjectRoleResponse(val roleName: String, val permissions: JsonObject, val priority: Int) {
    companion object {
        fun from(role: ProjectRoleDefinition) = ProjectRoleResponse(role.roleName, role.permissions, role.priority)
    }
}
