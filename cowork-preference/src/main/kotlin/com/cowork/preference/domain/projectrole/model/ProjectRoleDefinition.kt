package com.cowork.preference.domain.projectrole.model

import tools.jackson.databind.node.ObjectNode

data class ProjectRoleDefinition(
    val projectId: Long,
    val roleName: String,
    val permissions: ObjectNode,
    val priority: Int = 0,
)
