package com.cowork.preference.domain.accountrole.entity

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

data class AccountRoleDefinition(
    val id: Long,
    val name: String,
    val permissions: ObjectNode,
    val isDefault: Boolean,
    val deleted: Boolean,
    val stateOccurredAt: Instant,
)
