package com.cowork.preference.domain.setting.service

import com.cowork.preference.domain.access.permission.RolePermissionCatalogGroup
import com.cowork.preference.domain.access.permission.RolePermissionChannelType

interface QueryRolePermissionsService {
    fun execute(query: String?, channelType: RolePermissionChannelType?): List<RolePermissionCatalogGroup>
}
