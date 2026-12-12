package com.cowork.preference.domain.access.model

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

data class InitialProjectReadGrant(
    val accountId: Long,
    val sourceMembershipVersion: Instant,
    val sourceAuthorizationVersion: Instant,
) {
    companion object {
        fun fromJson(payload: ObjectNode): InitialProjectReadGrant {
            val membershipVersion = Instant.parse(payload.path("sourceMembershipVersion").stringValue(null))
            return InitialProjectReadGrant(
                InitialResourceAccessInput.positiveId(payload, "accountId"),
                membershipVersion,
                InitialResourceAccessInput.authorizationVersion(
                    payload,
                    "sourceAuthorizationVersion",
                    membershipVersion,
                ),
            )
        }
    }
}
