package com.cowork.team.domain.teamMember

import com.cowork.team.domain.teamMember.projection.TeamSettingProjectionRepository
import com.cowork.team.global.projection.ProjectionReadinessGate
import org.springframework.stereotype.Component

@Component
class TeamAgentAccess(
    private val projectionReadinessGate: ProjectionReadinessGate,
    private val teamSettingProjectionRepository: TeamSettingProjectionRepository,
) {
    fun filterAccessible(teamIds: List<Long>): List<Long> {
        if (teamIds.isEmpty()) return teamIds

        projectionReadinessGate.requireReady()
        val blocked = teamSettingProjectionRepository.findAgentBlockedTeamIds(teamIds)
        return teamIds.filterNot(blocked::contains)
    }
}
