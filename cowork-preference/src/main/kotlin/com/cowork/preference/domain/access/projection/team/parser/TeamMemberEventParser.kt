package com.cowork.preference.domain.access.projection.team.parser

import com.cowork.preference.domain.access.projection.ProjectionEventInput
import com.cowork.preference.domain.access.projection.team.model.TeamMemberEvent
import com.cowork.preference.domain.access.projection.team.model.TeamMemberRecordDecision
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.json.stringOrNull
import java.time.Instant

object TeamMemberEventParser {
    fun parse(key: String?, value: String?): TeamMemberRecordDecision = runCatching {
        require(!value.isNullOrBlank()) { "payload is required" }
        val payload = readJsonObject(value)
        val eventType = payload["eventType"].stringOrNull()
            ?: error("eventType must be a string")
        require(eventType in EVENT_TYPES) { "unsupported eventType '$eventType'" }

        val teamId = ProjectionEventInput.positiveLong(payload, "teamId")
        val userId = ProjectionEventInput.positiveLong(payload, "userId")
        require(key == "$teamId:$userId") { "record key must equal teamId:userId" }
        val role = payload["role"].stringOrNull() ?: error("role must be a string")
        require(role in ROLES) { "unsupported role '$role'" }
        val occurredAt = ProjectionEventInput.occurredAt(payload)

        val version = payload["authorizationVersion"].stringOrNull()
            ?: error("authorizationVersion must be an RFC3339 string")
        val authorizationVersion = Instant.parse(version)
        require(authorizationVersion > Instant.EPOCH && authorizationVersion <= occurredAt) {
            "authorizationVersion is outside the event version"
        }
        val event = TeamMemberEvent(eventType, teamId, userId, role, occurredAt, authorizationVersion)
        TeamMemberRecordDecision.Apply(event)
    }.getOrElse { error ->
        TeamMemberRecordDecision.Quarantine(error.message ?: "invalid team member record")
    }

    private val EVENT_TYPES = setOf("UPSERT", "DELETE")
    private val ROLES = setOf("OWNER", "ADMIN", "MEMBER")
}
