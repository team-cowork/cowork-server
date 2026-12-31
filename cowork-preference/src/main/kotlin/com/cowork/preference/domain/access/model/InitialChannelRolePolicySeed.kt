package com.cowork.preference.domain.access.model

import com.cowork.preference.domain.channelrole.model.ChannelRolePolicyPermissions
import com.cowork.preference.global.json.stringOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.Instant

data class InitialChannelRolePolicySeed(
    val actorId: Long,
    val actorMembershipVersion: Instant,
    val overwrites: List<InitialChannelRoleOverwrite>,
    val actorAuthorizationVersion: Instant,
) {
    companion object {
        fun fromJson(payload: JsonObject): InitialChannelRolePolicySeed {
            val values = payload["overwrites"] as? JsonArray ?: error("overwrites must be an array")
            val overwrites = values.map { value ->
                val overwrite = value as? JsonObject ?: error("initial overwrite must be an object")
                InitialChannelRoleOverwrite(
                    InitialResourceAccessInput.positiveId(overwrite, "roleId"),
                    ChannelRolePolicyPermissions.canonicalize(
                        requireNotNull(overwrite["permissions"] as? JsonObject),
                    ),
                )
            }
            require(overwrites.isNotEmpty() && overwrites.map { it.roleId }.distinct().size == overwrites.size) {
                "initial overwrites must contain distinct roles"
            }
            val membershipVersion = Instant.parse(payload["actorMembershipVersion"].stringOrNull())
            return InitialChannelRolePolicySeed(
                InitialResourceAccessInput.positiveId(payload, "actorId"),
                membershipVersion,
                overwrites,
                InitialResourceAccessInput.authorizationVersion(
                    payload,
                    "actorAuthorizationVersion",
                    membershipVersion,
                ),
            )
        }
    }
}
