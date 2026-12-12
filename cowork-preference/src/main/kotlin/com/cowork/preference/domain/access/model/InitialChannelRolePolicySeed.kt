package com.cowork.preference.domain.access.model

import com.cowork.preference.domain.channelrole.model.ChannelRolePolicyPermissions
import tools.jackson.databind.node.ObjectNode
import java.time.Instant

data class InitialChannelRolePolicySeed(
    val actorId: Long,
    val actorMembershipVersion: Instant,
    val overwrites: List<InitialChannelRoleOverwrite>,
    val actorAuthorizationVersion: Instant,
) {
    companion object {
        fun fromJson(payload: ObjectNode): InitialChannelRolePolicySeed {
            val overwrites = payload.required("overwrites").asArray().values().map { value ->
                val overwrite = value as? ObjectNode ?: error("initial overwrite must be an object")
                InitialChannelRoleOverwrite(
                    InitialResourceAccessInput.positiveId(overwrite, "roleId"),
                    ChannelRolePolicyPermissions.canonicalize(
                        requireNotNull(overwrite.get("permissions") as? ObjectNode),
                    ),
                )
            }
            require(overwrites.isNotEmpty() && overwrites.map { it.roleId }.distinct().size == overwrites.size) {
                "initial overwrites must contain distinct roles"
            }
            val membershipVersion = Instant.parse(payload.path("actorMembershipVersion").stringValue(null))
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
