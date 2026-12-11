package com.cowork.preference.domain.teamrole.repository

import com.cowork.preference.domain.teamrole.model.TeamRoleDefinition
import com.cowork.preference.domain.teamrole.model.TeamRoleState
import com.cowork.preference.global.outbox.PreferenceOutboxOrdering
import java.time.Instant

interface TeamRoleRepository {
    /** Callers hold [PreferenceOutboxOrdering] together with lifecycle cleanup and the emitted role state. */
    suspend fun ensureDefaultRole(teamId: Long): TeamRoleDefinition?

    suspend fun ensureManagedPolicy(teamId: Long, owner: Boolean): TeamRoleDefinition?

    suspend fun findManagedPolicy(teamId: Long, owner: Boolean): TeamRoleDefinition?

    suspend fun isTeamDeleted(teamId: Long): Boolean

    suspend fun markTeamDeleted(teamId: Long, occurredAt: Instant)

    suspend fun findRoles(teamId: Long): List<TeamRoleDefinition>

    suspend fun findRole(teamId: Long, roleId: Long): TeamRoleDefinition?

    suspend fun findRoleByName(teamId: Long, name: String): TeamRoleDefinition?

    suspend fun findRoleByNameExceptId(teamId: Long, name: String, roleId: Long): TeamRoleDefinition?

    suspend fun insertRole(
        teamId: Long,
        name: String,
        colorHex: String,
        priority: Int,
        mentionable: Boolean,
        permissions: Map<String, Boolean>,
    ): TeamRoleDefinition

    suspend fun updateRole(
        roleId: Long,
        name: String,
        colorHex: String,
        priority: Int,
        mentionable: Boolean,
        permissions: Map<String, Boolean>,
    ): TeamRoleDefinition

    suspend fun findAccountRoles(teamId: Long, accountId: Long): List<TeamRoleDefinition>

    /** 계정이 활성 멤버인 모든 팀에서 기본 역할과 할당 역할을 읽는다. cowork-team의 팀 생성 권한 판정과 같은 범위다. */
    suspend fun findRolesInMemberTeams(accountId: Long): List<TeamRoleDefinition>

    suspend fun findRoleStatePage(afterTeamId: Long, afterRoleId: Long, limit: Int): List<TeamRoleState>

    suspend fun deleteRoleWithTombstone(teamId: Long, roleId: Long, minimumOccurredAt: Instant): TeamRoleState
}
