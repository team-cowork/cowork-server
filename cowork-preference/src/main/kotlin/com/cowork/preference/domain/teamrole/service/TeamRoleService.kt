package com.cowork.preference.domain.teamrole.service

import com.cowork.preference.domain.access.projection.team.model.TeamMemberEvent
import com.cowork.preference.domain.channelrole.event.ChannelRolePolicyEvents
import com.cowork.preference.domain.channelrole.repository.ChannelRolePolicyRepository
import com.cowork.preference.domain.teamrole.event.TeamRoleEvents
import com.cowork.preference.domain.teamrole.model.AccountTeamRole
import com.cowork.preference.domain.teamrole.repository.TeamRoleAssignmentRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import org.vaxcer.core.Service
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class TeamRoleService(
    private val teamRoleRepository: TeamRoleRepository,
    private val teamRoleAssignmentRepository: TeamRoleAssignmentRepository,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
    private val channelRolePolicyRepository: ChannelRolePolicyRepository,
) {

    internal suspend fun ensureDefaultRole(teamId: Long): Boolean {
        val role = teamRoleRepository.ensureDefaultRole(teamId) ?: return false
        preferenceOutboxRepository.enqueue(
            TeamRoleEvents.roleUpserted(role, requireNotNull(role.updatedAt).toInstant()),
        )
        return true
    }

    internal suspend fun synchronizeMembershipPolicies(event: TeamMemberEvent) {
        for (owner in listOf(false, true)) {
            teamRoleRepository.ensureManagedPolicy(event.teamId, owner)?.let { role ->
                preferenceOutboxRepository.enqueue(
                    TeamRoleEvents.roleUpserted(role, requireNotNull(role.updatedAt).toInstant()),
                )
            }
        }
        val owner = teamRoleRepository.findManagedPolicy(event.teamId, true) ?: return
        val assignment = teamRoleAssignmentRepository.findAssignment(event.userId, event.teamId, owner.id)
        // The membership owner flag is a source fact used to bind the root policy, never an authorization bypass.
        if (event.role == "OWNER") {
            if (assignment == null) grantManagedPolicy(event, owner.id)
        } else if (assignment != null) {
            val tombstone = teamRoleAssignmentRepository.deleteAssignment(
                event.userId,
                event.teamId,
                owner.id,
                event.occurredAt,
            )
            preferenceOutboxRepository.enqueue(
                TeamRoleEvents.assignmentDeleted(assignment, tombstone.stateOccurredAt),
            )
            teamRoleRepository.findManagedPolicy(event.teamId, false)?.let {
                grantManagedPolicy(event, it.id)
            }
        }
    }

    private suspend fun grantManagedPolicy(event: TeamMemberEvent, roleId: Long) {
        teamRoleAssignmentRepository.assignRole(event.userId, event.teamId, roleId, event.occurredAt)
        val assignment = requireNotNull(teamRoleAssignmentRepository.findAssignment(event.userId, event.teamId, roleId))
        preferenceOutboxRepository.enqueue(
            TeamRoleEvents.assignmentUpserted(assignment, requireNotNull(assignment.updatedAt).toInstant()),
        )
    }

    internal suspend fun removeMemberRolesAtOrBefore(
        accountId: Long,
        teamId: Long,
        occurredAt: Instant,
        publishMemberFence: Boolean = true,
    ) {
        val removedAssignments = teamRoleAssignmentRepository.removeMemberRolesAtOrBefore(accountId, teamId, occurredAt)
        val tombstoneVersion = nextProjectionVersion(
            sequenceOf(occurredAt) + removedAssignments.asSequence().mapNotNull { it.updatedAt?.toInstant() },
        )
        // A delayed leave must not fence assignments granted after the member rejoined.
        val memberFence = if (publishMemberFence) {
            teamRoleAssignmentRepository.upsertMemberFence(
                teamId,
                accountId,
                tombstoneVersion,
            )
        } else {
            null
        }
        val assignmentTombstones = removedAssignments.map { assignment ->
            teamRoleAssignmentRepository.deleteAssignment(
                assignment.accountId,
                assignment.teamId,
                assignment.roleId,
                memberFence?.stateOccurredAt ?: tombstoneVersion,
            )
        }
        preferenceOutboxRepository.enqueueAll(
            assignmentTombstones.map { tombstone ->
                TeamRoleEvents.assignmentDeleted(
                    AccountTeamRole(tombstone.accountId, tombstone.teamId, tombstone.roleId),
                    tombstone.stateOccurredAt,
                )
            } +
                listOfNotNull(
                    memberFence?.let {
                        TeamRoleEvents.memberAssignmentsDeleted(teamId, accountId, it.stateOccurredAt)
                    },
                ),
        )
    }

    internal suspend fun deleteTeamRoles(teamId: Long, occurredAt: Instant) {
        teamRoleRepository.markTeamDeleted(teamId, occurredAt)
        val assignments = teamRoleAssignmentRepository.findMemberRoles(teamId)
        val roles = teamRoleRepository.findRoles(teamId)
        val policyEvents = deleteChannelRolePoliciesForTeam(teamId)
        val memberFences = assignments.groupBy(AccountTeamRole::accountId).mapValues { (accountId, memberAssignments) ->
            val minimum = nextProjectionVersion(
                sequenceOf(occurredAt) + memberAssignments.asSequence().mapNotNull { it.updatedAt?.toInstant() },
            )
            teamRoleAssignmentRepository.upsertMemberFence(teamId, accountId, minimum)
        }
        val assignmentTombstones = assignments.map { assignment ->
            teamRoleAssignmentRepository.deleteAssignment(
                assignment.accountId,
                assignment.teamId,
                assignment.roleId,
                requireNotNull(memberFences[assignment.accountId]).stateOccurredAt,
            )
        }
        val roleTombstones = roles.map { role ->
            teamRoleRepository.deleteRoleWithTombstone(teamId, role.id, occurredAt)
        }
        preferenceOutboxRepository.enqueueAll(
            buildList {
                addAll(policyEvents)
                assignmentTombstones.mapTo(this) { tombstone ->
                    TeamRoleEvents.assignmentDeleted(
                        AccountTeamRole(tombstone.accountId, tombstone.teamId, tombstone.roleId),
                        tombstone.stateOccurredAt,
                    )
                }
                memberFences.values.mapTo(this) { fence ->
                    TeamRoleEvents.memberAssignmentsDeleted(fence.teamId, fence.accountId, fence.stateOccurredAt)
                }
                roleTombstones.mapTo(this) { tombstone ->
                    TeamRoleEvents.roleDeleted(tombstone.teamId, tombstone.roleId, tombstone.stateOccurredAt)
                }
            },
        )
    }

    private suspend fun deleteChannelRolePoliciesForTeam(teamId: Long) =
        channelRolePolicyRepository.findPoliciesByTeam(teamId).map { policy ->
            deleteChannelRolePolicy(policy.teamId, policy.channelId, policy.roleId)
        }

    private suspend fun deleteChannelRolePolicy(teamId: Long, channelId: Long, roleId: Long): PreferenceEvent {
        val tombstone = channelRolePolicyRepository.deletePolicy(teamId, channelId, roleId)
        return ChannelRolePolicyEvents.channelRolePolicyState(
            teamId = tombstone.teamId,
            channelId = tombstone.channelId,
            roleId = tombstone.roleId,
            permissions = null,
            occurredAt = tombstone.stateOccurredAt,
            snapshot = false,
        )
    }

    private fun nextProjectionVersion(versions: Sequence<Instant>): Instant = requireNotNull(versions.maxOrNull())
        .truncatedTo(ChronoUnit.MICROS)
        .plus(1, ChronoUnit.MICROS)
}
