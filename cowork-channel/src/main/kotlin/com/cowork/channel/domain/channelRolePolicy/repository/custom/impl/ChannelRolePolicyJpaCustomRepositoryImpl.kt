package com.cowork.channel.domain.channelRolePolicy.repository.custom.impl

import com.cowork.channel.domain.channelRolePolicy.projection.QChannelRolePolicyProjection
import com.cowork.channel.domain.channelRolePolicy.projection.QTeamRoleProjection
import com.cowork.channel.domain.channelRolePolicy.repository.custom.ChannelRolePolicyJpaCustomRepository
import com.cowork.channel.domain.channelRolePolicy.repository.custom.ChannelRolePolicyRow
import com.cowork.channel.domain.channelRolePolicy.repository.custom.QChannelRolePolicyRow
import com.querydsl.jpa.impl.JPAQueryFactory
import org.springframework.stereotype.Repository

@Repository
class ChannelRolePolicyJpaCustomRepositoryImpl(private val jpaQueryFactory: JPAQueryFactory) :
    ChannelRolePolicyJpaCustomRepository {
    private val policy = QChannelRolePolicyProjection.channelRolePolicyProjection
    private val role = QTeamRoleProjection.teamRoleProjection

    override fun findActivePolicies(teamId: Long, channelId: Long): List<ChannelRolePolicyRow> = jpaQueryFactory
        .select(QChannelRolePolicyRow(policy.roleId, role.priority, policy.permissionsJson))
        .from(policy)
        .join(role).on(role.teamId.eq(policy.teamId), role.roleId.eq(policy.roleId))
        .where(
            policy.teamId.eq(teamId),
            policy.channelId.eq(channelId),
            policy.deleted.isFalse,
            policy.permissionsJson.isNotNull,
            role.deleted.isFalse,
        )
        .orderBy(role.priority.desc(), policy.roleId.asc())
        .fetch()
}
