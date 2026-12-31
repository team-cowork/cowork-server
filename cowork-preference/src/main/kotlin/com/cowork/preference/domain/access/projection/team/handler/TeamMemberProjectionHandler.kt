package com.cowork.preference.domain.access.projection.team.handler

import com.cowork.preference.domain.access.projection.team.model.TeamMemberCleanupScope
import com.cowork.preference.domain.access.projection.team.model.TeamMemberEvent
import com.cowork.preference.domain.access.projection.team.model.TeamMemberRecordDecision
import com.cowork.preference.domain.access.projection.team.parser.TeamMemberEventParser
import com.cowork.preference.domain.access.projection.team.policy.TeamMemberCleanupPolicy
import com.cowork.preference.domain.access.projection.team.repository.TeamMemberProjectionRepository
import com.cowork.preference.domain.channelrole.repository.ChannelAccessStateRepository
import com.cowork.preference.domain.projectrole.repository.ProjectAccessStateRepository
import com.cowork.preference.domain.teamrole.repository.TeamAccessStateRepository
import com.cowork.preference.domain.teamrole.service.TeamRoleService
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import com.cowork.preference.global.projection.checkpoint.repository.ProjectionCheckpointRepository
import com.cowork.preference.global.projection.consumer.ProjectionRecordHandler
import org.vaxcer.core.Component

@Component
class TeamMemberProjectionHandler(
    private val teamRoleService: TeamRoleService,
    private val teamMemberProjectionRepository: TeamMemberProjectionRepository,
    private val projectionCheckpointRepository: ProjectionCheckpointRepository,
    private val projectAccessStateRepository: ProjectAccessStateRepository,
    private val teamAccessStateRepository: TeamAccessStateRepository,
    private val channelAccessStateRepository: ChannelAccessStateRepository,
) : ProjectionRecordHandler {
    override suspend fun apply(checkpoint: ProjectionCheckpoint, key: String?, value: String?): String? =
        when (val decision = TeamMemberEventParser.parse(key, value)) {
            is TeamMemberRecordDecision.Apply -> {
                applyEvent(checkpoint, decision.event)
                null
            }

            is TeamMemberRecordDecision.Quarantine -> decision.reason
        }

    private suspend fun applyEvent(checkpoint: ProjectionCheckpoint, event: TeamMemberEvent) {
        projectionCheckpointRepository.applyAndAdvance(checkpoint) {
            val applied = teamMemberProjectionRepository.apply(event)
            if (event.eventType != "DELETE") {
                if (!applied) return@applyAndAdvance
                val defaultCreated = teamRoleService.ensureDefaultRole(event.teamId)
                teamRoleService.synchronizeMembershipPolicies(event)
                projectAccessStateRepository.refreshTeam(
                    event.teamId,
                    if (defaultCreated) null else event.userId,
                )
                teamAccessStateRepository.refresh(event.teamId, if (defaultCreated) null else event.userId)
                channelAccessStateRepository.refreshTeam(
                    event.teamId,
                    if (defaultCreated) null else event.userId,
                )
                return@applyAndAdvance
            }
            val scope = TeamMemberCleanupPolicy.scope(event)
            when (scope) {
                TeamMemberCleanupScope.TEAM -> {
                    teamRoleService.deleteTeamRoles(event.teamId, event.occurredAt)
                }

                TeamMemberCleanupScope.MEMBER -> {
                    teamRoleService.removeMemberRolesAtOrBefore(
                        event.userId,
                        event.teamId,
                        event.occurredAt,
                        publishMemberFence = applied,
                    )
                }
            }
            projectAccessStateRepository.removeTeamAssignments(
                event.teamId,
                if (scope == TeamMemberCleanupScope.TEAM) null else event.userId,
                cutoff = if (scope == TeamMemberCleanupScope.MEMBER) event.occurredAt else null,
            )
            val refreshedAccountId = if (scope == TeamMemberCleanupScope.TEAM) null else event.userId
            teamAccessStateRepository.refresh(event.teamId, refreshedAccountId)
            channelAccessStateRepository.refreshTeam(event.teamId, refreshedAccountId)
        }
    }
}
