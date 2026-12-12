package com.cowork.preference.domain.channelrole.repository

import com.cowork.preference.domain.channelrole.model.ChannelRolePolicyState
import tools.jackson.databind.node.ObjectNode

interface ChannelRolePolicyRepository {
    suspend fun canAccess(
        teamId: Long,
        accountId: Long,
        channelId: Long,
        permission: String,
        isPrivate: Boolean,
    ): Boolean

    suspend fun findPolicy(teamId: Long, channelId: Long, roleId: Long): ChannelRolePolicyState?

    suspend fun upsertPolicy(
        teamId: Long,
        channelId: Long,
        roleId: Long,
        permissions: ObjectNode,
    ): ChannelRolePolicyState

    suspend fun deletePolicy(teamId: Long, channelId: Long, roleId: Long): ChannelRolePolicyState

    suspend fun findPoliciesByRole(teamId: Long, roleId: Long): List<ChannelRolePolicyState>

    suspend fun findPoliciesByTeam(teamId: Long): List<ChannelRolePolicyState>

    suspend fun findPoliciesByChannel(teamId: Long, channelId: Long): List<ChannelRolePolicyState>

    /** 채널의 역할별 덮어쓰기를 잠금 없이 읽는다. 권한 조회 API 전용이다. */
    suspend fun findOverwritesForRead(teamId: Long, channelId: Long): Map<Long, Map<String, Boolean>>

    suspend fun findPolicyPage(
        afterTeamId: Long,
        afterChannelId: Long,
        afterRoleId: Long,
        limit: Int,
    ): List<ChannelRolePolicyState>
}
