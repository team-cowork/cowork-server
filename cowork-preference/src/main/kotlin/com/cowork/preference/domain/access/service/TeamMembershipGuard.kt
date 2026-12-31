package com.cowork.preference.domain.access.service

import com.cowork.preference.domain.access.exception.TeamMembershipDeniedException
import com.cowork.preference.domain.access.exception.TeamMembershipProjectionNotReadyException
import com.cowork.preference.domain.access.permission.PermissionKeys
import com.cowork.preference.domain.access.permission.RolePolicy
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection
import com.cowork.preference.domain.access.projection.team.repository.TeamMemberProjectionRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Component
import org.vaxcer.core.Qualifier

/**
 * 팀 범위 Preference API 호출자가 대상 팀에 접근할 권한이 있는지 [TeamMemberProjectionRepository] projection으로 검증한다.
 * 활성 팀 멤버십을 먼저 확인한 뒤 기본 역할과 사용자 정의 역할의 권한을 합산한다.
 */
@Component
class TeamMembershipGuard(
    private val teamMemberProjectionRepository: TeamMemberProjectionRepository,
    @Qualifier("teamReadiness") private val readiness: ProjectionReadinessView,
    private val teamRoleRepository: TeamRoleRepository,
) {
    /** 팀 조회 최소 권한: 활성 팀 멤버. */
    suspend fun requireMember(teamId: Long, requester: RequesterContext) {
        requireActiveMember(teamId, requester.userId)
    }

    /** 팀 멤버 projection만 읽는 조회가 오래된 멤버십을 쓰지 않게 한다. */
    fun requireProjectionReady() {
        if (!readiness.isReady) {
            throw TeamMembershipProjectionNotReadyException("team member projection is not ready")
        }
    }

    /** 팀 설정은 manage_team, 닉네임 형식 키만 수정할 때는 manage_nickname_format도 허용한다. */
    suspend fun requireSettingsManager(teamId: Long, requester: RequesterContext, settingKeys: Set<String>) {
        val member = requireActiveMember(teamId, requester.userId)
        val roles = teamRoleRepository.findAccountRoles(teamId, member.accountId)
        if (roles.any { RolePolicy.allows(it.permissions, PermissionKeys.MANAGE_TEAM) }) return
        if (settingKeys.isNotEmpty() &&
            NICKNAME_FORMAT_KEYS.containsAll(settingKeys) &&
            roles.any { RolePolicy.allows(it.permissions, PermissionKeys.MANAGE_NICKNAME_FORMAT) }
        ) {
            return
        }
        throw TeamMembershipDeniedException("팀 설정을 관리할 권한이 없습니다.")
    }

    private suspend fun requireActiveMember(teamId: Long, accountId: Long): TeamMemberProjection {
        requireProjectionReady()
        val member = teamMemberProjectionRepository.findByTeamIdAndAccountId(teamId, accountId)
        if (member == null || member.deleted) {
            throw TeamMembershipDeniedException("팀 멤버만 접근할 수 있습니다.")
        }
        return member
    }

    private companion object {
        val NICKNAME_FORMAT_KEYS = setOf("nickname_format_enforced", "nickname_format_example")
    }
}
