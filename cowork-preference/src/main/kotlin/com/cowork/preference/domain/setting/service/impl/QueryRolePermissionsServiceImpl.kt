package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.permission.RolePermission
import com.cowork.preference.domain.access.permission.RolePermissionCatalogGroup
import com.cowork.preference.domain.access.permission.RolePermissionChannelType
import com.cowork.preference.domain.setting.service.QueryRolePermissionsService
import org.vaxcer.core.Service

@Service
class QueryRolePermissionsServiceImpl : QueryRolePermissionsService {
    override fun execute(query: String?, channelType: RolePermissionChannelType?): List<RolePermissionCatalogGroup> =
        RolePermission.catalog(query, channelType)
}
