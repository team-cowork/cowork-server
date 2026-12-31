package com.cowork.channel.domain.channelRolePolicy.repository.custom

interface ChannelRolePolicyJpaCustomRepository {
    fun findActivePolicies(teamId: Long, channelId: Long): List<ChannelRolePolicyRow>
}
