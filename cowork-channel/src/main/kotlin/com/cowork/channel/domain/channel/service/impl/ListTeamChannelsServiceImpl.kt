package com.cowork.channel.domain.channel.service.impl

import com.cowork.channel.domain.channel.entity.Channel
import com.cowork.channel.domain.channel.repository.ChannelRepository
import com.cowork.channel.domain.channel.service.ListTeamChannelsService
import com.cowork.channel.domain.channel.service.TeamPermissionService
import com.cowork.channel.domain.channelRolePolicy.service.ChannelMessageReadPolicyEvaluator
import com.cowork.channel.global.policy.TeamAgentAccess
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class ListTeamChannelsServiceImpl(
    private val channelRepository: ChannelRepository,
    private val teamPermissionService: TeamPermissionService,
    private val channelMessageReadPolicyEvaluator: ChannelMessageReadPolicyEvaluator,
    private val teamAgentAccess: TeamAgentAccess,
) : ListTeamChannelsService {

    @Transactional(readOnly = true)
    override fun execute(userId: Long, teamId: Long, isAgent: Boolean): List<Channel> {
        teamPermissionService.requireTeamMember(teamId, userId)
        if (isAgent && !teamAgentAccess.isAllowed(teamId)) return emptyList()

        val structurallyVisible = channelRepository.findActiveByTeamIdOrderByPositionAscIdAsc(teamId)
        return channelMessageReadPolicyEvaluator.filterReadable(teamId, userId, structurallyVisible)
    }
}
