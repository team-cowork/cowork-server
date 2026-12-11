package com.cowork.preference.domain.access.projection.team.repository

import com.cowork.preference.domain.access.projection.team.model.TeamMemberEvent
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection

interface TeamMemberProjectionRepository {
    suspend fun apply(event: TeamMemberEvent): Boolean

    /** command processor의 트랜잭션 안에서만 사용한다. 동시 projection 갱신과의 순서를 보장하기 위해 행을 잠근다. */
    suspend fun findByTeamIdAndAccountIdForShare(teamId: Long, accountId: Long): TeamMemberProjection?

    /** 트랜잭션 밖의 단순 조회(authorization guard 등)에 사용한다. 잠금이 없어 projection consumer의 갱신 트랜잭션을 기다리지 않는다. */
    suspend fun findByTeamIdAndAccountId(teamId: Long, accountId: Long): TeamMemberProjection?
}
