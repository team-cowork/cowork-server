package com.cowork.preference.domain.access.service

import com.cowork.preference.domain.access.exception.ProjectionNotReadyException
import com.cowork.preference.domain.access.exception.ResourceAccessDeniedException
import com.cowork.preference.domain.access.permission.RolePolicy
import com.cowork.preference.domain.access.projection.project.entity.ProjectLifecycleProjection
import com.cowork.preference.domain.access.projection.project.repository.ProjectLifecycleProjectionRepository
import com.cowork.preference.domain.access.projection.team.repository.TeamMemberProjectionRepository
import com.cowork.preference.domain.projectrole.repository.ProjectRoleRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.emptyJsonObject
import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Component
import org.vaxcer.core.Qualifier

/** 프로젝트 조회와 설정 관리는 각각 유효한 read와 manage 권한으로 판단한다. */
@Component
class ProjectAccessGuard(
    private val projectLifecycleProjectionRepository: ProjectLifecycleProjectionRepository,
    private val teamMemberProjectionRepository: TeamMemberProjectionRepository,
    @Qualifier("projectAccessReadiness") private val readiness: ProjectionReadinessView,
    private val projectRoleRepository: ProjectRoleRepository,
    private val teamRoleRepository: TeamRoleRepository,
) {
    /** 프로젝트 설정·역할 조회: read 권한 보유자 또는 프로젝트 관리자. */
    suspend fun requireMember(projectId: Long, requester: RequesterContext) {
        activeTeamId(projectId, requester.userId)
        val allowed = projectRoleRepository.canRead(projectId, requester.userId)
        if (!allowed) throw ResourceAccessDeniedException("프로젝트 읽기 권한이 없습니다.")
    }

    /**
     * 유효 권한 조회 조건이다. 프로젝트가 속한 팀의 활성 멤버만 통과한다.
     * 읽기 권한이 없는 멤버도 거부 사유를 확인할 수 있도록 프로젝트 읽기 권한은 요구하지 않는다.
     */
    suspend fun requireTeamMember(projectId: Long, requester: RequesterContext): ProjectLifecycleProjection =
        activeProject(projectId, requester.userId)

    /** 프로젝트 설정 수정: manage 권한 보유자 또는 관리자 정책. */
    suspend fun requireManager(projectId: Long, requester: RequesterContext) {
        activeTeamId(projectId, requester.userId)
        if (!projectRoleRepository.canManage(projectId, requester.userId)) {
            throw ResourceAccessDeniedException("프로젝트 설정을 관리할 권한이 없습니다.")
        }
    }

    suspend fun requireRoleCreation(projectId: Long, requester: RequesterContext, permissions: JsonObject) {
        requireRoleMutation(projectId, requester, permissions, removing = false)
    }

    suspend fun requireRoleAssignment(
        projectId: Long,
        requester: RequesterContext,
        roleName: String,
        accountId: Long,
    ) {
        val permissions =
            projectRoleRepository.findRole(projectId, roleName)?.permissions ?: emptyJsonObject
        val actor = requireRoleMutation(projectId, requester, permissions, removing = false)
        requireManageableTargets(actor, listOf(accountId), requireActiveMember = true)
    }

    suspend fun requireRoleRemoval(projectId: Long, requester: RequesterContext, roleName: String, accountId: Long) {
        val permissions =
            projectRoleRepository.findRole(projectId, roleName)?.permissions ?: emptyJsonObject
        val actor = requireRoleMutation(projectId, requester, permissions, removing = true)
        if (accountId != requester.userId) {
            requireManageableTargets(actor, listOf(accountId), requireActiveMember = false)
        }
    }

    suspend fun requireRoleDeletion(projectId: Long, requester: RequesterContext, roleName: String) {
        val permissions =
            projectRoleRepository.findRole(projectId, roleName)?.permissions ?: emptyJsonObject
        val actor = requireRoleMutation(projectId, requester, permissions, removing = true)
        if (actor.administrator) return
        val accountIds = projectRoleRepository.findMemberRoles(projectId)
            .filter { it.roleName == roleName && it.accountId != requester.userId }.map { it.accountId }.distinct()
        requireManageableTargets(actor, accountIds, requireActiveMember = false)
    }

    private suspend fun requireRoleMutation(
        projectId: Long,
        requester: RequesterContext,
        permissions: JsonObject,
        removing: Boolean,
    ): RoleActor {
        val actorTeamId = activeTeamId(projectId, requester.userId)
        val actorRoles = teamRoleRepository.findAccountRoles(actorTeamId, requester.userId)
        val administrator = actorRoles.any {
            RolePolicy.allows(it.permissions, "administrator")
        }
        if (administrator) return RoleActor(actorTeamId, true, Int.MAX_VALUE)
        val effective = projectRoleRepository.effectivePermissions(projectId, requester.userId)
        if (!effective.read || actorRoles.none { it.permissions["manage_roles"] == true }) {
            throw ResourceAccessDeniedException("프로젝트 역할을 관리할 권한이 없습니다.")
        }
        // Removing a read deny can restore additional inherited permissions on the target.
        if (removing && permissions.values.any { it.booleanOrNull() == false }) {
            throw ResourceAccessDeniedException("거부 정책을 제거하려면 팀 관리자 권한이 필요합니다.")
        }
        val held = mapOf(
            "read" to effective.read,
            "write" to effective.write,
            "manage" to effective.manage,
            "reorder" to effective.reorder,
            "channel_archive" to effective.channelArchive,
            "board_read" to effective.boardRead,
            "board_write" to effective.boardWrite,
        )
        if (!removing &&
            permissions.any { (key, value) -> value.booleanOrNull() == true && held[key] != true }
        ) {
            throw ResourceAccessDeniedException("보유하지 않은 프로젝트 권한은 부여할 수 없습니다.")
        }
        return RoleActor(actorTeamId, false, actorRoles.maxOfOrNull { it.priority } ?: 0)
    }

    private suspend fun requireManageableTargets(
        actor: RoleActor,
        accountIds: List<Long>,
        requireActiveMember: Boolean,
    ) {
        if (actor.administrator && !requireActiveMember) return
        accountIds.forEach { accountId ->
            val target = teamMemberProjectionRepository.findByTeamIdAndAccountId(actor.teamId, accountId)?.takeUnless {
                it.deleted
            }
            if (target == null) {
                if (requireActiveMember) throw ResourceAccessDeniedException("프로젝트 팀 멤버만 접근할 수 있습니다.")
                return@forEach
            }
            if (actor.administrator) return@forEach
            val targetRoles = teamRoleRepository.findAccountRoles(actor.teamId, accountId)
            if (targetRoles.any { RolePolicy.allows(it.permissions, "administrator") }) {
                throw ResourceAccessDeniedException("팀 관리자의 프로젝트 역할은 변경할 수 없습니다.")
            }
            val targetPriority = targetRoles.maxOfOrNull { it.priority } ?: 0
            if (targetPriority >= actor.maxPriority) {
                throw ResourceAccessDeniedException("자신의 최상위 역할보다 높거나 같은 멤버의 프로젝트 역할은 변경할 수 없습니다.")
            }
        }
    }

    private suspend fun activeTeamId(projectId: Long, accountId: Long): Long =
        activeProject(projectId, accountId).teamId

    private suspend fun activeProject(projectId: Long, accountId: Long): ProjectLifecycleProjection {
        if (!readiness.isReady) {
            throw ProjectionNotReadyException("project lifecycle or team member projection is not ready")
        }
        val project = projectLifecycleProjectionRepository.findById(projectId)?.takeUnless { it.deleted }
            ?: throw ResourceAccessDeniedException("프로젝트 팀 멤버만 접근할 수 있습니다.")
        val member = teamMemberProjectionRepository.findByTeamIdAndAccountId(project.teamId, accountId)
        if (member == null || member.deleted) {
            throw ResourceAccessDeniedException("프로젝트 팀 멤버만 접근할 수 있습니다.")
        }
        return project
    }

    private data class RoleActor(val teamId: Long, val administrator: Boolean, val maxPriority: Int)
}
