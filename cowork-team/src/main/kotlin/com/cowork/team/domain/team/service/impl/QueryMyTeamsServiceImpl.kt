package com.cowork.team.domain.team.service.impl

import com.cowork.team.domain.team.presentation.data.response.TeamSummaryResponse
import com.cowork.team.domain.team.repository.TeamRepository
import com.cowork.team.domain.team.service.QueryMyTeamsService
import com.cowork.team.domain.teamMember.TeamMemberships
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class QueryMyTeamsServiceImpl(
    private val teamMemberships: TeamMemberships,
    private val teamRepository: TeamRepository,
) : QueryMyTeamsService {

    @Transactional(readOnly = true)
    override fun execute(userId: Long): List<TeamSummaryResponse> {
        val teamIds = teamMemberships.teamIds(userId)
        val teams = teamRepository.findAllById(teamIds).associateBy { it.id }
        return teamIds.mapNotNull { teamId -> teams[teamId]?.let(TeamSummaryResponse::of) }
    }
}
