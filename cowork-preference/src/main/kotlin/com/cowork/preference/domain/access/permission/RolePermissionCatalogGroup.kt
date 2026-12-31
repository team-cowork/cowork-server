package com.cowork.preference.domain.access.permission

import kotlinx.serialization.Serializable

@Serializable
data class RolePermissionCatalogGroup(
    val key: String,
    val title: String,
    val permissions: List<RolePermissionCatalogEntry>,
)

@Serializable
data class RolePermissionCatalogEntry(
    val key: String,
    val title: String,
    val description: String,
    val channelTypes: Set<RolePermissionChannelType>,
)
