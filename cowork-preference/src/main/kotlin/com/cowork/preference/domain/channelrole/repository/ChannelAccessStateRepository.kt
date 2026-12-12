package com.cowork.preference.domain.channelrole.repository

interface ChannelAccessStateRepository {
    /** 채널 하나의 모든 멤버 판정 결과를 다시 계산한다. 팀 채널이 아니면 아무것도 하지 않는다. */
    suspend fun refreshChannel(channelId: Long)

    /** 팀의 모든 채널 판정 결과를 다시 계산한다. [accountId]가 null이면 팀의 모든 멤버를 다시 계산한다. */
    suspend fun refreshTeam(teamId: Long, accountId: Long? = null)

    suspend fun publishSnapshot()
}
