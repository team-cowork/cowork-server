package com.cowork.preference.domain.channelrole.repository.impl

import com.cowork.preference.domain.channelrole.model.ChannelRolePolicyState
import com.cowork.preference.global.json.readJsonObject
import kotlinx.serialization.json.JsonObject
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.MappedTable

// The permissions column is NOT NULL. Null permissions represent only tombstones. (Claude, 2026-12-31T04:08:43Z)
internal fun DatabaseClient.channelRolePolicies(): MappedTable<ChannelRolePolicyState> = table(
    "tb_channel_role_policies",
    primaryKey = listOf(
        ChannelRolePolicyState::teamId,
        ChannelRolePolicyState::channelId,
        ChannelRolePolicyState::roleId,
    ),
) {
    json(ChannelRolePolicyState::permissions, JsonObject::toString, ::readJsonObject)
}
