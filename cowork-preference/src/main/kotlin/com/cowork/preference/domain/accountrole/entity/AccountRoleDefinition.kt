package com.cowork.preference.domain.accountrole.entity

import kotlinx.serialization.json.JsonObject
import java.time.Instant

data class AccountRoleDefinition(
    val id: Long,
    val name: String,
    val permissions: JsonObject,
    val isDefault: Boolean,
    val deleted: Boolean,
    val stateOccurredAt: Instant,
)
