package com.cowork.preference.domain.projectrole.model

import kotlinx.serialization.json.JsonObject

data class ProjectRoleDefinition(
    val projectId: Long,
    val roleName: String,
    val permissions: JsonObject,
    val priority: Int = 0,
)
