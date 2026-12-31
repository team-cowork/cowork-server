package com.cowork.channel.domain.thread.repository

import com.cowork.channel.domain.thread.entity.Thread
import com.cowork.channel.domain.thread.repository.custom.ThreadJpaCustomRepository
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface ThreadRepository :
    JpaRepository<Thread, Long>,
    ThreadJpaCustomRepository {

    fun existsByParentMessageId(parentMessageId: String): Boolean

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM Thread t WHERE t.id = :threadId")
    fun findByIdForUpdate(@Param("threadId") threadId: Long): Thread?
}
