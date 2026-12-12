package com.cowork.preference.domain.access.projection.dm.repository

import com.cowork.preference.domain.access.projection.dm.model.DmParticipantEvent

interface DmParticipantProjectionRepository {
    /** 높은 source version을 우선하고 같은 version에서는 삭제를 우선한다. 반영되었으면 true를 반환한다. */
    suspend fun apply(event: DmParticipantEvent): Boolean

    /** authorization guard용 단순 조회다. 잠금이 없어 projection consumer의 갱신 트랜잭션을 기다리지 않는다. */
    suspend fun isActiveParticipant(channelId: Long, accountId: Long): Boolean
}
