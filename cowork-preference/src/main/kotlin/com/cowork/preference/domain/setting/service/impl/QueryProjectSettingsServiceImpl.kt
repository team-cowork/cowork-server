package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.service.ProjectAccessGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.setting.service.QueryProjectSettingsService
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class QueryProjectSettingsServiceImpl(
    private val preferenceSettingsStore: PreferenceSettingsStore,
    private val projectAccessGuard: ProjectAccessGuard,
) : QueryProjectSettingsService {
    override suspend fun execute(projectId: Long, requester: RequesterContext): ObjectNode {
        projectAccessGuard.requireMember(projectId, requester)
        return preferenceSettingsStore.getSettings(ResourceType.PROJECT, projectId)
    }
}
