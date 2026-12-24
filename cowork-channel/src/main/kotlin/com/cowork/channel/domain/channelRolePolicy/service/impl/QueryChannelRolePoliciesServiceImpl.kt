package com.cowork.channel.domain.channelRolePolicy.service.impl

import com.cowork.channel.domain.channel.service.ChannelAccessGuard
import com.cowork.channel.domain.channel.service.TeamPermissionService
import com.cowork.channel.domain.channel.service.support.ChannelPermissionSupport
import com.cowork.channel.domain.channelRolePolicy.presentation.data.response.ChannelRolePolicyResponse
import com.cowork.channel.domain.channelRolePolicy.projection.ChannelRolePolicyProjectionRepository
import com.cowork.channel.domain.channelRolePolicy.service.QueryChannelRolePoliciesService
import com.cowork.channel.global.projection.ProjectionReadinessGate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.readValue

@Service
class QueryChannelRolePoliciesServiceImpl(
    private val channelAccessGuard: ChannelAccessGuard,
    private val teamPermissionService: TeamPermissionService,
    private val channelPermissionSupport: ChannelPermissionSupport,
    private val channelRolePolicyProjectionRepository: ChannelRolePolicyProjectionRepository,
    private val projectionReadinessGate: ProjectionReadinessGate,
    private val objectMapper: ObjectMapper,
) : QueryChannelRolePoliciesService {
    @Transactional(readOnly = true)
    override fun execute(actorId: Long, channelId: Long): List<ChannelRolePolicyResponse> {
        projectionReadinessGate.requireReady()
        val channel = channelAccessGuard.findChannelOrThrow(channelId)
        val teamId = channelAccessGuard.requireTeamChannel(channel)
        teamPermissionService.requireTeamMember(teamId, actorId)
        channelPermissionSupport.requireRolePolicyAccess(channel, actorId)
        return channelRolePolicyProjectionRepository.findActivePolicies(teamId, channelId).map {
            ChannelRolePolicyResponse(
                roleId = it.roleId,
                priority = it.priority,
                permissions = objectMapper.readValue(it.permissionsJson),
            )
        }
    }
}
