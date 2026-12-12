package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.service.TeamMembershipGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.model.SettingSchema
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.setting.service.UpdateTeamSettingsService
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class UpdateTeamSettingsServiceImpl(
    private val preferenceSettingsStore: PreferenceSettingsStore,
    private val teamMembershipGuard: TeamMembershipGuard,
) : UpdateTeamSettingsService {
    override suspend fun execute(teamId: Long, requester: RequesterContext, settings: ObjectNode): ObjectNode {
        teamMembershipGuard.requireSettingsManager(
            teamId,
            requester,
            SettingSchema.filter(ResourceType.TEAM, settings).propertyNames().toSet(),
        )
        return preferenceSettingsStore.updateSettings(ResourceType.TEAM, teamId, settings).getOrThrow()
    }
}
