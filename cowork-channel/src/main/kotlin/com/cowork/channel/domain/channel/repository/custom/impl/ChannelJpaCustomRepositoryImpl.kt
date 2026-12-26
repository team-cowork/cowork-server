package com.cowork.channel.domain.channel.repository.custom.impl

import com.cowork.channel.domain.channel.entity.Channel
import com.cowork.channel.domain.channel.entity.QChannel.Companion.channel
import com.cowork.channel.domain.channel.repository.custom.ArchivedChannelCursor
import com.cowork.channel.domain.channel.repository.custom.ChannelJpaCustomRepository
import com.querydsl.jpa.impl.JPAQueryFactory
import org.springframework.stereotype.Repository

@Repository
class ChannelJpaCustomRepositoryImpl(private val jpaQueryFactory: JPAQueryFactory) : ChannelJpaCustomRepository {
    override fun findActiveByTeam(teamId: Long, q: String?): List<Channel> = activeChannels(teamId)
        .where(q?.let(channel.name::contains))
        .orderBy(channel.position.asc(), channel.id.asc())
        .fetch()

    override fun findActiveByProject(teamId: Long, projectId: Long): List<Channel> = activeChannels(teamId)
        .where(channel.projectId.eq(projectId))
        .orderBy(channel.id.asc())
        .fetch()

    override fun searchArchived(
        teamId: Long,
        channelId: Long?,
        projectId: Long?,
        q: String?,
        cursor: ArchivedChannelCursor?,
        size: Int,
    ): List<Channel> = jpaQueryFactory.selectFrom(channel)
        .where(
            channel.teamId.eq(teamId),
            channel.archivedAt.isNotNull,
            channelId?.let(channel.id::eq),
            projectId?.let(channel.projectId::eq),
            q?.let(channel.name::contains),
            cursor?.let(::afterCursor),
        )
        .orderBy(channel.archivedAt.desc(), channel.id.desc())
        .limit(size.toLong())
        .fetch()

    private fun activeChannels(teamId: Long) = jpaQueryFactory.selectFrom(channel)
        .where(channel.teamId.eq(teamId), channel.archivedAt.isNull)

    private fun afterCursor(cursor: ArchivedChannelCursor) = channel.archivedAt.lt(cursor.archivedAt)
        .or(channel.archivedAt.eq(cursor.archivedAt).and(channel.id.lt(cursor.id)))
}
