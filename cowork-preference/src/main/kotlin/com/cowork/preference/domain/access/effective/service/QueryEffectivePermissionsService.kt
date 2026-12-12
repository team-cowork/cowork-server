package com.cowork.preference.domain.access.effective.service

import com.cowork.preference.domain.access.effective.model.EffectivePermissionQuery
import com.cowork.preference.domain.access.effective.model.EffectivePermissionResult
import com.cowork.preference.global.security.RequesterContext

interface QueryEffectivePermissionsService {
    suspend fun execute(requester: RequesterContext, query: EffectivePermissionQuery): EffectivePermissionResult
}
