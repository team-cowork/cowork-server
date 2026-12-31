package com.cowork.preference.domain.teamrole.repository.impl

import com.cowork.preference.domain.access.permission.PolicyRole
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection
import com.cowork.preference.domain.access.projection.team.repository.impl.teamMembers
import com.cowork.preference.domain.teamrole.model.TeamRolePermissions
import com.cowork.preference.global.json.readJsonObject
import kotlinx.coroutines.flow.toList
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.Row
import org.vaxcer.data.SqlJson
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** 팀 권한과 채널 권한 판정 결과가 함께 쓰는 팀 멤버와 역할 입력. */
internal class TeamAccessInputs private constructor(
    private val members: Map<Long, TeamMemberProjection>,
    private val defaults: List<PolicyRole>,
    private val assigned: Map<Long, List<PolicyRole>>,
) {
    val memberIds: Set<Long> get() = members.keys

    fun isActive(accountId: Long): Boolean = accountId in members

    fun roles(accountId: Long): List<PolicyRole> = defaults + assigned[accountId].orEmpty()

    /** 활성 멤버가 아니면 1970-01-01이다. */
    fun membershipVersion(accountId: Long): OffsetDateTime =
        (members[accountId]?.sourceOccurredAt ?: Instant.EPOCH).atOffset(ZoneOffset.UTC)

    fun authorizationVersion(accountId: Long): OffsetDateTime? =
        members[accountId]?.authorizationVersion?.atOffset(ZoneOffset.UTC)

    companion object {
        /** [accountId]가 null이면 팀의 모든 멤버를 읽는다. 삭제된 팀에는 활성 멤버가 없다. */
        suspend fun load(databaseClient: DatabaseClient, teamId: Long, accountId: Long?): TeamAccessInputs {
            val members = databaseClient.teamMembers().find {
                where(TeamMemberProjection::teamId, teamId)
                where(TeamMemberProjection::deleted, false)
                not {
                    whereIn(TeamMemberProjection::teamId, databaseClient.deletedTeams(), DeletedTeam::teamId) {
                        where(DeletedTeam::teamId, teamId)
                    }
                }
                if (accountId != null) where(TeamMemberProjection::accountId, accountId)
            }.toList().associateBy { it.accountId }
            val roles = databaseClient.sql(
                "SELECT d.id, d.name, d.permissions, d.is_default, a.account_id FROM tb_team_role_definitions d " +
                    "LEFT JOIN tb_account_team_roles a ON a.role_id = d.id AND a.team_id = d.team_id " +
                    "AND ($2::bigint IS NULL OR a.account_id = $2) " +
                    "WHERE d.team_id = $1 AND (d.is_default OR a.account_id IS NOT NULL)",
            )
                .bind(0, teamId)
                .bindNullable(1, accountId)
                .map { row -> row.getOrNull<Long>("account_id") to row.policyRole() }.list()
            return TeamAccessInputs(
                members,
                roles.map { it.second }.filter { it.isDefault }.distinct(),
                roles.mapNotNull { (accountId, role) ->
                    accountId?.takeUnless { role.isDefault }?.let { it to role }
                }.groupBy({ it.first }, { it.second }),
            )
        }

        private fun Row.policyRole() = PolicyRole(
            get<Long>("id"),
            get<String>("name"),
            TeamRolePermissions.fromStored(readJsonObject(get<SqlJson>("permissions").text)),
            get<Boolean>("is_default"),
        )
    }
}
