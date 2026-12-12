package com.cowork.preference.domain.access.permission

data class RolePermissionCatalogGroup(
    val key: String,
    val title: String,
    val permissions: List<RolePermissionCatalogEntry>,
)

data class RolePermissionCatalogEntry(
    val key: String,
    val title: String,
    val description: String,
    val channelTypes: Set<RolePermissionChannelType>,
)
