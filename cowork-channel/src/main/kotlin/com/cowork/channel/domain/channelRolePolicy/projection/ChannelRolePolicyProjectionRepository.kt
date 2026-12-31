package com.cowork.channel.domain.channelRolePolicy.projection

import com.cowork.channel.domain.channelRolePolicy.repository.custom.ChannelRolePolicyJpaCustomRepository
import org.springframework.data.jpa.repository.JpaRepository

interface ChannelRolePolicyProjectionRepository :
    JpaRepository<ChannelRolePolicyProjection, String>,
    ChannelRolePolicyJpaCustomRepository {
    fun findAllByTeamIdAndChannelIdInAndRoleIdInAndDeletedFalse(
        teamId: Long,
        channelIds: Set<Long>,
        roleIds: Set<Long>,
    ): List<ChannelRolePolicyProjection>
}
