package com.cowork.channel.domain.thread.repository.custom

import com.cowork.channel.domain.thread.entity.Thread
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable

interface ThreadJpaCustomRepository {
    fun findActiveByChannel(channelId: Long, includeArchived: Boolean, pageable: Pageable): Page<Thread>
}
