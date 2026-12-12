package com.cowork.preference.domain.accountrole.entity

import java.time.Instant

data class AccountRoleAssignment(
    val accountId: Long,
    val roleId: Long,
    val deleted: Boolean,
    val stateOccurredAt: Instant,
)
