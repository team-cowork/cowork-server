package com.cowork.channel.domain.thread.service.impl

import com.cowork.channel.domain.channel.service.ChannelAccessGuard
import com.cowork.channel.domain.channel.service.TeamPermissionService
import com.cowork.channel.domain.thread.presentation.data.response.ThreadResponse
import com.cowork.channel.domain.thread.repository.ThreadRepository
import com.cowork.channel.domain.thread.service.GetThreadsService
import com.cowork.channel.domain.thread.service.ThreadListSortPolicy
import com.cowork.channel.global.policy.TeamAgentAccess
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class GetThreadsServiceImpl(
    private val threadRepository: ThreadRepository,
    private val channelAccessGuard: ChannelAccessGuard,
    private val teamPermissionService: TeamPermissionService,
    private val teamAgentAccess: TeamAgentAccess,
) : GetThreadsService {

    @Transactional(readOnly = true)
    override fun getThreads(
        userId: Long,
        channelId: Long,
        includeArchived: Boolean,
        pageable: Pageable,
        isAgent: Boolean,
    ): Page<ThreadResponse> {
        val channel = channelAccessGuard.findChannelOrThrow(channelId)
        teamPermissionService.requireChannelAccess(channel, userId)
        if (isAgent) channel.teamId?.let(teamAgentAccess::requireAllowed)
        ThreadListSortPolicy.requireAllowed(pageable.sort)

        return threadRepository.findActiveByChannel(channelId, includeArchived, pageable).map(ThreadResponse::of)
    }
}
