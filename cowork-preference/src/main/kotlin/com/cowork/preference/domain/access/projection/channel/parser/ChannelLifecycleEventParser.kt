package com.cowork.preference.domain.access.projection.channel.parser

import com.cowork.preference.domain.access.model.InitialChannelRolePolicySeed
import com.cowork.preference.domain.access.projection.ProjectionEventInput
import com.cowork.preference.domain.access.projection.channel.model.ChannelLifecycleEvent
import com.cowork.preference.domain.access.projection.channel.model.ChannelLifecycleRecordDecision
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.json.stringOrNull

object ChannelLifecycleEventParser {
    fun parse(key: String?, value: String?): ChannelLifecycleRecordDecision = runCatching {
        require(!value.isNullOrBlank()) { "payload is required" }
        val payload = readJsonObject(value)
        val eventType = payload["eventType"].stringOrNull()
            ?: error("eventType must be a string")
        require(eventType in EVENT_TYPES) { "unsupported eventType '$eventType'" }

        val channelId = ProjectionEventInput.positiveLong(payload, "channelId")
        require(key == channelId.toString()) { "record key must equal channelId" }
        val teamId = ProjectionEventInput.optionalPositiveLong(payload, "teamId")
        val occurredAt = ProjectionEventInput.occurredAt(payload)

        val isPrivate =
            payload["isPrivate"].booleanOrNull() ?: error("isPrivate must be a boolean")
        val channelType = payload["type"].stringOrNull()?.takeIf { it.isNotBlank() }
            ?: error("type must be a non-blank string")
        val archived = payload["archived"].booleanOrNull() ?: error("archived must be a boolean")

        val event = ChannelLifecycleEvent(
            channelId,
            teamId,
            eventType == "DELETED",
            occurredAt,
            isPrivate,
            channelType,
            ProjectionEventInput.optionalObject(
                payload,
                "initialRolePolicySeed",
            )?.let(InitialChannelRolePolicySeed::fromJson),
            archived = archived,
        )
        ChannelLifecycleRecordDecision.Apply(event)
    }.getOrElse { error ->
        ChannelLifecycleRecordDecision.Quarantine(error.message ?: "invalid channel lifecycle record")
    }

    private val EVENT_TYPES = setOf("CREATED", "UPDATED", "DELETED")
}
