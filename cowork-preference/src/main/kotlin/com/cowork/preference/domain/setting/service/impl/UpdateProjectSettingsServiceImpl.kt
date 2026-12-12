package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.service.ProjectAccessGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.setting.service.UpdateProjectSettingsService
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class UpdateProjectSettingsServiceImpl(
    private val preferenceSettingsStore: PreferenceSettingsStore,
    private val projectAccessGuard: ProjectAccessGuard,
) : UpdateProjectSettingsService {
    override suspend fun execute(projectId: Long, requester: RequesterContext, settings: ObjectNode): ObjectNode {
        projectAccessGuard.requireManager(projectId, requester)
        return preferenceSettingsStore.updateSettings(ResourceType.PROJECT, projectId, settings).getOrThrow()
    }
}
