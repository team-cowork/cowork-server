package com.cowork.preference.domain.teamrole.command

import com.cowork.preference.domain.teamrole.command.model.TeamRoleCommand
import com.cowork.preference.domain.teamrole.command.model.TeamRoleCommandEnvelope
import com.cowork.preference.domain.teamrole.command.model.TeamRoleCommandRoleInput
import com.cowork.preference.domain.teamrole.command.model.TeamRoleCommandType
import com.cowork.preference.domain.teamrole.model.TeamRolePermissions
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.command.model.CommandDecision
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.util.UUID

object TeamRoleCommandParser {
    fun parse(key: String?, value: String?): CommandDecision<TeamRoleCommand, TeamRoleCommandEnvelope> {
        val json = runCatching {
            require(!value.isNullOrBlank()) { "payload is required" }
            readJsonObject(value)
        }.getOrElse {
            return CommandDecision.Quarantine(it.message ?: "invalid team role command")
        }
        val envelope = runCatching { envelope(json) }.getOrElse {
            return CommandDecision.Quarantine(it.message ?: "invalid team role command envelope")
        }
        return runCatching { command(key, json, envelope) }
            .fold(
                onSuccess = { CommandDecision.Apply(it) },
                onFailure = {
                    CommandDecision.Reject(
                        envelope,
                        it.message ?: "invalid team role command",
                    )
                },
            )
    }

    private fun envelope(json: ObjectNode): TeamRoleCommandEnvelope {
        val operationId = requiredString(json, "operationId")
        require(runCatching { UUID.fromString(operationId) }.isSuccess) { "operationId is invalid" }
        val idempotencyKey = requiredString(json, "idempotencyKey")
        require(idempotencyKey.length <= 128) { "idempotencyKey is too long" }
        val requestHash = requiredString(json, "requestHash")
        require(REQUEST_HASH.matches(requestHash)) { "requestHash is invalid" }
        val commandType = runCatching { TeamRoleCommandType.valueOf(requiredString(json, "commandType")) }
            .getOrElse { error("commandType is invalid") }
        val teamId = positiveLong(json.get("teamId"), "teamId")
        return TeamRoleCommandEnvelope(operationId, idempotencyKey, requestHash, commandType, teamId)
    }

    private fun command(key: String?, json: ObjectNode, envelope: TeamRoleCommandEnvelope): TeamRoleCommand {
        require(json.get("schemaVersion")?.takeIf { it.isNumber }?.intValue() == SCHEMA_VERSION) {
            "unsupported schemaVersion"
        }
        require(key == envelope.teamId.toString()) { "record key must equal teamId" }
        val actorId = positiveLong(json.get("actorId"), "actorId")
        val actorMembershipVersion = instant(json, "actorMembershipVersion")
        val targetAccountId = optionalPositiveLong(json.get("targetAccountId"), "targetAccountId")
        val targetMembershipVersion = optionalInstant(json, "targetMembershipVersion")
        val roleId = optionalPositiveLong(json.get("roleId"), "roleId")
        val role = json.get("role")?.takeUnless { it.isNull }?.let {
            require(it is ObjectNode) { "role must be an object" }
            roleInput(it)
        }
        val submittedAt = instant(json, "submittedAt")

        when (envelope.commandType) {
            TeamRoleCommandType.CREATE -> {
                require(roleId == null && targetAccountId == null && targetMembershipVersion == null) {
                    "CREATE contains unrelated target fields"
                }
                require(
                    role?.name != null && role.colorHex != null && role.priority != null &&
                        role.mentionable != null && role.permissions != null,
                ) { "CREATE role state is incomplete" }
            }

            TeamRoleCommandType.UPDATE -> {
                require(roleId != null && role != null) { "UPDATE requires roleId and role" }
                require(targetAccountId == null && targetMembershipVersion == null) {
                    "UPDATE contains unrelated target fields"
                }
            }

            TeamRoleCommandType.DELETE -> {
                require(roleId != null && role == null && targetAccountId == null && targetMembershipVersion == null) {
                    "DELETE contract is invalid"
                }
            }

            TeamRoleCommandType.ASSIGN, TeamRoleCommandType.REVOKE -> {
                require(roleId != null && targetAccountId != null && targetMembershipVersion != null && role == null) {
                    "${envelope.commandType} contract is invalid"
                }
            }
        }

        return TeamRoleCommand(
            envelope.operationId,
            envelope.idempotencyKey,
            envelope.requestHash,
            envelope.commandType,
            envelope.teamId,
            actorId,
            actorMembershipVersion,
            targetAccountId,
            targetMembershipVersion,
            roleId,
            role,
            submittedAt,
        )
    }

    private fun roleInput(json: ObjectNode): TeamRoleCommandRoleInput = TeamRoleCommandRoleInput(
        name = json.get("name")?.takeUnless { it.isNull }?.let {
            it.stringValue(null)
                ?: error("role.name must be a string")
        },
        colorHex = json.get("colorHex")?.takeUnless { it.isNull }?.let {
            it.stringValue(null)
                ?: error("role.colorHex must be a string")
        },
        priority = json.get("priority")?.takeUnless { it.isNull }?.let {
            require(it.isIntegralNumber && it.canConvertToLong()) { "role.priority must be an integer" }
            require(it.canConvertToInt()) { "role.priority is out of range" }
            it.intValue()
        },
        mentionable = json.get("mentionable")?.takeUnless { it.isNull }?.let {
            require(it.isBoolean) { "role.mentionable must be boolean" }
            it.booleanValue()
        },
        permissions = json.get("permissions")?.takeUnless { it.isNull }?.let { value ->
            val permissions = value as? ObjectNode ?: error("role.permissions must be an object")
            TeamRolePermissions.fromRequest(permissions)
        },
    )

    private fun requiredString(json: ObjectNode, field: String): String =
        json.get(field)?.stringValue(null)?.takeIf(String::isNotBlank) ?: error("$field is required")

    private fun positiveLong(value: JsonNode?, field: String): Long {
        require(value != null && value.isIntegralNumber && value.canConvertToLong()) { "$field must be an integer" }
        val parsed = value.longValue()
        require(parsed > 0) { "$field must be positive" }
        return parsed
    }

    private fun optionalPositiveLong(value: JsonNode?, field: String): Long? =
        value?.takeUnless { it.isNull }?.let { positiveLong(it, field) }

    private fun instant(json: ObjectNode, field: String): Instant = optionalInstant(json, field)
        ?: error("$field is required")

    private fun optionalInstant(json: ObjectNode, field: String): Instant? =
        json.get(field)?.takeUnless { it.isNull }?.let { value ->
            val text = value.stringValue(null) ?: error("$field must be an RFC3339 string")
            runCatching { Instant.parse(text) }.getOrElse { error("$field must be an RFC3339 instant") }
        }

    const val SCHEMA_VERSION = 2

    private val REQUEST_HASH = Regex("^[0-9a-f]{64}$")
}
