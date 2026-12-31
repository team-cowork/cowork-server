package com.cowork.preference.domain.access.service

import com.cowork.preference.domain.access.permission.PermissionKeys
import com.cowork.preference.domain.access.permission.RolePolicy
import com.cowork.preference.domain.access.projection.channel.entity.ChannelLifecycleProjection
import com.cowork.preference.domain.access.projection.channel.model.ChannelLifecycleEvent
import com.cowork.preference.domain.access.projection.project.entity.ProjectLifecycleProjection
import com.cowork.preference.domain.access.projection.project.model.ProjectLifecycleEvent
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection
import com.cowork.preference.domain.access.projection.team.repository.TeamMemberProjectionRepository
import com.cowork.preference.domain.access.repository.InitialResourceAccessRepository
import com.cowork.preference.domain.access.repository.ResourceAccessHistoryRepository
import com.cowork.preference.domain.channelrole.event.ChannelRolePolicyEvents
import com.cowork.preference.domain.channelrole.model.ChannelRolePermissionResolver
import com.cowork.preference.domain.channelrole.repository.ChannelRolePolicyRepository
import com.cowork.preference.domain.projectrole.repository.ProjectRoleRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.projection.readiness.ProjectionReadiness
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vaxcer.core.Qualifier
import org.vaxcer.core.Service
import java.time.Instant

@Service
class InitialResourceAccessService(
    private val initialResourceAccessRepository: InitialResourceAccessRepository,
    private val resourceAccessHistoryRepository: ResourceAccessHistoryRepository,
    private val teamMemberProjectionRepository: TeamMemberProjectionRepository,
    private val teamRoleRepository: TeamRoleRepository,
    private val channelRolePolicyRepository: ChannelRolePolicyRepository,
    private val projectRoleRepository: ProjectRoleRepository,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
    @Qualifier("teamReadiness") private val teamReadiness: ProjectionReadiness,
) {

    suspend fun channel(event: ChannelLifecycleEvent, current: ChannelLifecycleProjection) {
        if (event.deleted || current.deleted) {
            initialResourceAccessRepository.claim("CHANNEL", event.channelId)
            return
        }
        val seed = event.initialRolePolicySeed ?: return
        if (!initialResourceAccessRepository.claim("CHANNEL", event.channelId)) return
        val teamId = event.teamId ?: return
        if (current.teamId != teamId || teamRoleRepository.isTeamDeleted(teamId)) return
        val actor = actor(
            teamId,
            seed.actorId,
            seed.actorMembershipVersion,
            seed.actorAuthorizationVersion,
        ) ?: return
        if (resourceAccessHistoryRepository.hasChannelPolicyHistory(teamId, event.channelId)) return
        val actorRoles = teamRoleRepository.findAccountRoles(teamId, seed.actorId)
        val teamRoles = teamRoleRepository.findRoles(teamId).associateBy { it.id }
        val survivingOverwrites = seed.overwrites.filter { it.roleId in teamRoles }
        if (survivingOverwrites.size != seed.overwrites.size) {
            logger().warn(
                "Skip deleted roles in initial channel access [teamId={}, channelId={}, skippedRoles={}]",
                teamId,
                event.channelId,
                seed.overwrites.size - survivingOverwrites.size,
            )
        }
        fun skip(reason: String) {
            logger().warn(
                "Skip initial channel access [teamId={}, channelId={}, reason={}]",
                teamId,
                event.channelId,
                reason,
            )
        }
        if (survivingOverwrites.isEmpty()) return skip("No requested roles remain")
        if (!actorRoles.any { RolePolicy.allows(it.permissions, "administrator") }) {
            fun allowed(permission: String) = actorRoles.any { it.permissions[permission] == true }
            if (!allowed(
                    PermissionKeys.MANAGE_CHANNELS,
                )
            ) {
                return skip("Creator no longer has channel management permission")
            }
            if (survivingOverwrites.any { overwrite ->
                    overwrite.permissions.keys.any { !allowed(it) }
                }
            ) {
                return skip("Creator does not hold the remaining overwrite permissions")
            }
            val accessPermission = when (current.channelType) {
                "TEXT" -> PermissionKeys.MESSAGE_READ
                "VOICE" -> PermissionKeys.VOICE_CONNECT
                else -> return skip("Channel type is unsupported")
            }
            val overwrites = survivingOverwrites.associateBy { it.roleId }
            val canAccess = ChannelRolePermissionResolver.resolve(
                actorRoles.map { role ->
                    ChannelRolePermissionResolver.RolePermission(
                        role.isDefault,
                        role.permissions[accessPermission] == true,
                        overwrites[role.id]?.permissions?.get(accessPermission).booleanOrNull(),
                    )
                },
                accessPermission,
                current.isPrivate,
            )
            if (!canAccess) return skip("Remaining overwrites do not grant creator access")
        }
        for ((roleId, permissions) in survivingOverwrites) {
            val state = channelRolePolicyRepository.upsertPolicy(
                teamId,
                event.channelId,
                roleId,
                permissions,
            )
            preferenceOutboxRepository.enqueue(
                ChannelRolePolicyEvents.channelRolePolicyState(
                    teamId,
                    event.channelId,
                    roleId,
                    state.permissions,
                    state.stateOccurredAt,
                    snapshot = false,
                ),
            )
        }
    }

    suspend fun project(event: ProjectLifecycleEvent, current: ProjectLifecycleProjection): Boolean {
        if (event.deleted || current.deleted) {
            initialResourceAccessRepository.claim("PROJECT", event.projectId)
            return false
        }
        val seed = event.initialReadGrant ?: return false
        if (!initialResourceAccessRepository.claim("PROJECT", event.projectId)) return false
        if (current.teamId != event.teamId || current.createdBy != seed.accountId || !current.isPrivate) return false
        if (teamRoleRepository.isTeamDeleted(event.teamId)) return false
        val actor = actor(
            event.teamId,
            seed.accountId,
            seed.sourceMembershipVersion,
            seed.sourceAuthorizationVersion,
        ) ?: return false
        if (teamRoleRepository.findAccountRoles(event.teamId, actor.accountId).any {
                RolePolicy.allows(it.permissions, "administrator")
            } ||
            resourceAccessHistoryRepository.hasProjectAccessHistory(event.projectId)
        ) {
            return false
        }
        val actorRoles = teamRoleRepository.findAccountRoles(event.teamId, seed.accountId)
        if (listOf(PermissionKeys.MANAGE_PROJECTS, PermissionKeys.PROJECT_READ).any { permission ->
                actorRoles.none { it.permissions[permission] == true }
            }
        ) {
            return false
        }
        projectRoleRepository.insertRole(
            event.projectId,
            INITIAL_PROJECT_ROLE_NAME,
            buildJsonObject { put("read", true) },
            0,
        )
        projectRoleRepository.assignRole(seed.accountId, event.projectId, INITIAL_PROJECT_ROLE_NAME)
        return true
    }

    private suspend fun actor(
        teamId: Long,
        accountId: Long,
        membershipVersion: Instant,
        authorizationVersion: Instant,
    ): TeamMemberProjection? {
        check(teamReadiness.isReady) { "Team projection is not ready for initial access" }
        val member = teamMemberProjectionRepository.findByTeamIdAndAccountIdForShare(teamId, accountId)
        check(member != null && !member.sourceOccurredAt.isBefore(membershipVersion)) {
            "Team membership is behind initial access version"
        }
        return member.takeIf { !it.deleted && it.authorizationVersion == authorizationVersion }
    }

    companion object {
        const val INITIAL_PROJECT_ROLE_NAME = "초기 접근"
    }
}
