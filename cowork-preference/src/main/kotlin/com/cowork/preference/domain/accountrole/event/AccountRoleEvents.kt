package com.cowork.preference.domain.accountrole.event

import com.cowork.preference.domain.accountrole.entity.AccountRoleAssignment
import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.messaging.event.PreferenceEventPayload.basePayload
import com.cowork.preference.global.messaging.event.PreferenceTopics
import kotlinx.serialization.json.put

object AccountRoleEvents {
    fun roleChanged(role: AccountRoleDefinition): PreferenceEvent = PreferenceEvent(
        topic = PreferenceTopics.ACCOUNT_ROLE_TOPIC,
        key = "role:${role.id}",
        payload = basePayload("ROLE", role.stateOccurredAt) {
            put("id", role.id)
            put("name", role.name)
            put("permissions", role.permissions)
            put("isDefault", role.isDefault)
            put("roleId", role.id)
            put("deleted", role.deleted)
        },
        occurredAt = role.stateOccurredAt,
    )

    fun assignmentChanged(assignment: AccountRoleAssignment): PreferenceEvent = PreferenceEvent(
        topic = PreferenceTopics.ACCOUNT_ROLE_TOPIC,
        key = "assignment:${assignment.accountId}:${assignment.roleId}",
        payload = basePayload("ASSIGNMENT", assignment.stateOccurredAt) {
            put("roleId", assignment.roleId)
            put("accountId", assignment.accountId)
            put("deleted", assignment.deleted)
        },
        occurredAt = assignment.stateOccurredAt,
    )
}
