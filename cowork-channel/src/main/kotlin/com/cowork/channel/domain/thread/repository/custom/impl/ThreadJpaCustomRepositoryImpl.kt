package com.cowork.channel.domain.thread.repository.custom.impl

import com.cowork.channel.domain.thread.entity.QThread.Companion.thread
import com.cowork.channel.domain.thread.entity.Thread
import com.cowork.channel.domain.thread.entity.ThreadStatus
import com.cowork.channel.domain.thread.repository.custom.ThreadJpaCustomRepository
import com.querydsl.core.types.dsl.PathBuilder
import com.querydsl.jpa.impl.JPAQueryFactory
import jakarta.persistence.EntityManager
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.support.Querydsl
import org.springframework.data.support.PageableExecutionUtils
import org.springframework.stereotype.Repository

@Repository
class ThreadJpaCustomRepositoryImpl(
    private val jpaQueryFactory: JPAQueryFactory,
    private val entityManager: EntityManager,
) : ThreadJpaCustomRepository {
    private val querydsl = Querydsl(entityManager, PathBuilder(thread.type, thread.metadata))

    override fun findActiveByChannel(channelId: Long, includeArchived: Boolean, pageable: Pageable): Page<Thread> {
        val conditions = thread.channelId.eq(channelId)
            .and(thread.status.eq(ThreadStatus.ACTIVE))
            .and(if (includeArchived) null else thread.isArchived.isFalse)
        val query = jpaQueryFactory.selectFrom(thread).where(conditions)
        val threads = querydsl.applyPagination(pageable, query).fetch()
        return PageableExecutionUtils.getPage(threads, pageable) {
            jpaQueryFactory.select(thread.count()).from(thread).where(conditions).fetchOne() ?: 0L
        }
    }
}
