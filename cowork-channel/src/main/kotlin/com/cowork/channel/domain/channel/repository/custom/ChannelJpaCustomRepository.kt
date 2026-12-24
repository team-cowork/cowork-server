package com.cowork.channel.domain.channel.repository.custom

import com.cowork.channel.domain.channel.entity.Channel

interface ChannelJpaCustomRepository {
    fun findActiveByTeam(teamId: Long, q: String? = null): List<Channel>

    fun findActiveByProject(teamId: Long, projectId: Long): List<Channel>

    fun searchArchived(
        teamId: Long,
        channelId: Long?,
        projectId: Long?,
        q: String?,
        cursor: ArchivedChannelCursor?,
        size: Int,
    ): List<Channel>
}
