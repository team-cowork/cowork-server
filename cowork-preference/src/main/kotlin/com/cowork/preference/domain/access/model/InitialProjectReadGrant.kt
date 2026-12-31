package com.cowork.preference.domain.access.model

import com.cowork.preference.global.json.stringOrNull
import kotlinx.serialization.json.JsonObject
import java.time.Instant

data class InitialProjectReadGrant(
    val accountId: Long,
    val sourceMembershipVersion: Instant,
    val sourceAuthorizationVersion: Instant,
) {
    companion object {
        fun fromJson(payload: JsonObject): InitialProjectReadGrant {
            val membershipVersion = Instant.parse(payload["sourceMembershipVersion"].stringOrNull())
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
