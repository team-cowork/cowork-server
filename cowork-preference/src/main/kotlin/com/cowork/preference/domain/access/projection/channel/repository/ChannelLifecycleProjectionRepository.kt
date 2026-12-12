package com.cowork.preference.domain.access.projection.channel.repository

import com.cowork.preference.domain.access.projection.channel.entity.ChannelLifecycleProjection
import com.cowork.preference.domain.access.projection.channel.model.ChannelLifecycleEvent

interface ChannelLifecycleProjectionRepository {
    /**
     * 높은 source version을 우선하고 같은 version에서는 삭제를 우선한다. 삭제된 채널은 되살아나지 않으므로
     * 이후 도착한 active state는 version과 무관하게 삭제 fence를 덮어쓰지 못한다.
     */
    suspend fun apply(event: ChannelLifecycleEvent): Boolean

    suspend fun findForUpdate(channelId: Long): ChannelLifecycleProjection?

    /** 트랜잭션 밖의 단순 조회(authorization guard 등)에 사용한다. 잠금이 없어 projection consumer의 갱신 트랜잭션을 기다리지 않는다. */
    suspend fun findById(channelId: Long): ChannelLifecycleProjection?
}
