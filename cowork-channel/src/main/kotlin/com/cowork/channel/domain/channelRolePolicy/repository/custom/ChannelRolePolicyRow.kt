package com.cowork.channel.domain.channelRolePolicy.repository.custom

import com.querydsl.core.annotations.QueryProjection

data class ChannelRolePolicyRow @QueryProjection constructor(
    val roleId: Long,
    val priority: Int,
    val permissionsJson: String,
)
