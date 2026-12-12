package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.service.TeamMembershipGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.setting.service.QueryTeamSettingsService
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class QueryTeamSettingsServiceImpl(
    private val preferenceSettingsStore: PreferenceSettingsStore,
    private val teamMembershipGuard: TeamMembershipGuard,
) : QueryTeamSettingsService {
    override suspend fun execute(teamId: Long, requester: RequesterContext): ObjectNode {
        teamMembershipGuard.requireMember(teamId, requester)
        return preferenceSettingsStore.getSettings(ResourceType.TEAM, teamId)
    }
}
