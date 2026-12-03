package com.cowork.team.domain.teamMember.projection

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface TeamSettingProjectionRepository : JpaRepository<TeamSettingProjection, Long> {
    @Query("select s.teamId from TeamSettingProjection s where s.teamId in :teamIds and s.agentAccessAllowed = false")
    fun findAgentBlockedTeamIds(teamIds: Collection<Long>): Set<Long>
}
