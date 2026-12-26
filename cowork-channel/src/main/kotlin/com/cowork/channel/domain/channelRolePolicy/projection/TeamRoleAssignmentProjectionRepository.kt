package com.cowork.channel.domain.channelRolePolicy.projection

import org.springframework.data.jpa.repository.JpaRepository

interface TeamRoleAssignmentProjectionRepository : JpaRepository<TeamRoleAssignmentProjection, String> {
    fun findAllByTeamIdAndAccountIdAndDeletedFalse(teamId: Long, accountId: Long): List<TeamRoleAssignmentProjection>

    fun findAllByTeamIdAndAccountId(teamId: Long, accountId: Long): List<TeamRoleAssignmentProjection>

    fun findAllByTeamIdAndRoleId(teamId: Long, roleId: Long): List<TeamRoleAssignmentProjection>
}
