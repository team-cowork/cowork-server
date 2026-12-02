package com.cowork.team.domain.team.service.impl

import com.cowork.team.domain.team.presentation.data.response.TeamSummaryResponse
import com.cowork.team.domain.team.repository.TeamRepository
import com.cowork.team.domain.team.service.QueryMyTeamsService
import com.cowork.team.domain.teamMember.TeamAgentAccess
import com.cowork.team.domain.teamMember.TeamMemberships
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class QueryMyTeamsServiceImpl(
    private val teamMemberships: TeamMemberships,
    private val teamRepository: TeamRepository,
    private val teamAgentAccess: TeamAgentAccess,
) : QueryMyTeamsService {

    @Transactional(readOnly = true)
    override fun execute(userId: Long, isAgent: Boolean): List<TeamSummaryResponse> {
        val memberships = teamMemberships.teamIds(userId)
        val teamIds = if (isAgent) teamAgentAccess.filterAccessible(memberships) else memberships
        if (teamIds.isEmpty()) return emptyList()

        val teams = teamRepository.findAllById(teamIds).associateBy { it.id }
        return teamIds.mapNotNull { teamId -> teams[teamId]?.let(TeamSummaryResponse::of) }
    }
}
