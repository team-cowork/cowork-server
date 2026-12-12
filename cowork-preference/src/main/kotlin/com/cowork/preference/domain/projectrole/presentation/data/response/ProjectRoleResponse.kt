package com.cowork.preference.domain.projectrole.presentation.data.response

import com.cowork.preference.domain.projectrole.model.ProjectRoleDefinition
import tools.jackson.databind.node.ObjectNode

data class ProjectRoleResponse(val roleName: String, val permissions: ObjectNode, val priority: Int) {
    companion object {
        fun from(role: ProjectRoleDefinition) = ProjectRoleResponse(role.roleName, role.permissions, role.priority)
    }
}
