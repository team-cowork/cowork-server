package com.cowork.preference.domain.teamrole.repository

interface TeamAccessStateRepository {
    /** 팀 권한 판정 결과를 다시 계산한다. [accountId]가 null이면 팀의 모든 멤버를 다시 계산한다. */
    suspend fun refresh(teamId: Long, accountId: Long? = null)

    suspend fun publishSnapshot()
}
