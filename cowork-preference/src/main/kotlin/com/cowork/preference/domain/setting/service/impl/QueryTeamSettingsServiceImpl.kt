package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.service.TeamMembershipGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.setting.service.QueryTeamSettingsService
import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Service

@Service
class QueryTeamSettingsServiceImpl(
    private val preferenceSettingsStore: PreferenceSettingsStore,
    private val teamMembershipGuard: TeamMembershipGuard,
) : QueryTeamSettingsService {
    override suspend fun execute(teamId: Long, requester: RequesterContext): JsonObject {
        teamMembershipGuard.requireMember(teamId, requester)
        return preferenceSettingsStore.getSettings(ResourceType.TEAM, teamId)
    }
}
