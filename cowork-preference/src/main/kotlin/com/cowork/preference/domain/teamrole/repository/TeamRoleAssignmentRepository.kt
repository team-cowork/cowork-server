package com.cowork.preference.domain.teamrole.repository

import com.cowork.preference.domain.teamrole.model.AccountTeamRole
import com.cowork.preference.domain.teamrole.model.TeamRoleAssignmentState
import com.cowork.preference.domain.teamrole.model.TeamRoleDefinition
import com.cowork.preference.domain.teamrole.model.TeamRoleMemberFence
import java.time.Instant

interface TeamRoleAssignmentRepository {
    suspend fun findMemberRoles(teamId: Long): List<AccountTeamRole>

    suspend fun findAssignment(accountId: Long, teamId: Long, roleId: Long): AccountTeamRole?

    suspend fun findAssignmentStatePage(
        afterTeamId: Long,
        afterAccountId: Long,
        afterRoleId: Long,
        limit: Int,
    ): List<TeamRoleAssignmentState>

    suspend fun findMemberFencePage(afterTeamId: Long, afterAccountId: Long, limit: Int): List<TeamRoleMemberFence>

    suspend fun assignRole(
        accountId: Long,
        teamId: Long,
        roleId: Long,
        sourceMembershipVersion: Instant,
    ): TeamRoleDefinition

    suspend fun deleteAssignment(
        accountId: Long,
        teamId: Long,
        roleId: Long,
        minimumOccurredAt: Instant,
    ): TeamRoleAssignmentState

    suspend fun removeMemberRolesAtOrBefore(
        accountId: Long,
        teamId: Long,
        membershipVersion: Instant,
    ): List<AccountTeamRole>

    suspend fun upsertMemberFence(teamId: Long, accountId: Long, minimumOccurredAt: Instant): TeamRoleMemberFence
}
