package com.cowork.preference.domain.access.projection.project.parser

import com.cowork.preference.domain.access.model.InitialProjectReadGrant
import com.cowork.preference.domain.access.projection.ProjectionEventInput
import com.cowork.preference.domain.access.projection.project.model.ProjectLifecycleEvent
import com.cowork.preference.domain.access.projection.project.model.ProjectLifecycleRecordDecision
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.json.stringOrNull

object ProjectLifecycleEventParser {
    fun parse(key: String?, value: String?): ProjectLifecycleRecordDecision = runCatching {
        require(!value.isNullOrBlank()) { "payload is required" }
        val payload = readJsonObject(value)
        val eventType = payload["eventType"].stringOrNull()
            ?: error("eventType must be a string")
        require(eventType in EVENT_TYPES) { "unsupported eventType '$eventType'" }

        val projectId = ProjectionEventInput.positiveLong(payload, "projectId")
        require(key == projectId.toString()) { "record key must equal projectId" }
        val teamId = ProjectionEventInput.positiveLong(payload, "teamId")
        val occurredAt = ProjectionEventInput.occurredAt(payload)

        ProjectLifecycleRecordDecision.Apply(
            ProjectLifecycleEvent(
                projectId,
                teamId,
                eventType == "DELETED",
                occurredAt,
                ProjectionEventInput.optionalPositiveLong(payload, "createdBy"),
                payload["isPrivate"].booleanOrNull() ?: error("isPrivate must be a boolean"),
                ProjectionEventInput.optionalObject(
                    payload,
                    "initialReadGrant",
                )?.let(InitialProjectReadGrant::fromJson),
            ),
        )
    }.getOrElse { error ->
        ProjectLifecycleRecordDecision.Quarantine(error.message ?: "invalid project lifecycle record")
    }

    private val EVENT_TYPES = setOf("CREATED", "UPDATED", "DELETED")
}
