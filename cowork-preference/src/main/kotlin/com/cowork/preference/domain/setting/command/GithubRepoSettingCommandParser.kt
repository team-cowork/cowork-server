package com.cowork.preference.domain.setting.command

import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommand
import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommandEnvelope
import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommandType
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.command.model.CommandDecision
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.util.UUID

object GithubRepoSettingCommandParser {
    fun parse(
        key: String?,
        value: String?,
    ): CommandDecision<GithubRepoSettingCommand, GithubRepoSettingCommandEnvelope> {
        val json = runCatching {
            require(!value.isNullOrBlank()) { "payload is required" }
            readJsonObject(value)
        }.getOrElse {
            return CommandDecision.Quarantine(it.message ?: "invalid GitHub repo setting command")
        }
        val envelope = runCatching { envelope(json) }.getOrElse {
            return CommandDecision.Quarantine(
                it.message ?: "invalid GitHub repo setting command envelope",
            )
        }
        return runCatching { command(key, json, envelope) }
            .fold(
                onSuccess = { CommandDecision.Apply(it) },
                onFailure = {
                    CommandDecision.Reject(
                        envelope,
                        it.message ?: "invalid GitHub repo setting command",
                    )
                },
            )
    }

    private fun envelope(json: ObjectNode): GithubRepoSettingCommandEnvelope {
        val operationId = requiredString(json, "operationId")
        require(runCatching { UUID.fromString(operationId) }.isSuccess) { "operationId must be a UUID" }
        val idempotencyKey = requiredString(json, "idempotencyKey")
        require(idempotencyKey.length <= 128) { "idempotencyKey is too long" }
        val repoId = positiveLong(json.get("repoId"), "repoId")
        return GithubRepoSettingCommandEnvelope(operationId, idempotencyKey, repoId)
    }

    private fun command(
        key: String?,
        json: ObjectNode,
        envelope: GithubRepoSettingCommandEnvelope,
    ): GithubRepoSettingCommand {
        require(json.get("schemaVersion")?.takeIf { it.isNumber }?.intValue() == 1) { "unsupported schemaVersion" }
        val commandType = runCatching {
            GithubRepoSettingCommandType.valueOf(requiredString(json, "commandType"))
        }.getOrElse { error("unsupported commandType") }
        require(key == envelope.repoId.toString()) { "record key must equal repoId" }
        val settings = json.get("settings")?.takeUnless { it.isNull }
        val labelAutoApply = when (commandType) {
            GithubRepoSettingCommandType.UPDATE -> {
                val settingsObject = settings as? ObjectNode ?: error("UPDATE settings is required")
                require(settingsObject.propertyNames().toSet() == setOf("label_auto_apply")) {
                    "UPDATE settings contract is invalid"
                }
                settingsObject.get("label_auto_apply")?.booleanValueOpt()?.orElse(null)
                    ?: error("label_auto_apply must be boolean")
            }

            GithubRepoSettingCommandType.DELETE -> {
                require(settings == null) { "DELETE settings must be null or absent" }
                null
            }
        }
        val requestedBy = when (commandType) {
            GithubRepoSettingCommandType.UPDATE -> positiveLong(
                json.get("requestedBy"),
                "requestedBy",
            )

            GithubRepoSettingCommandType.DELETE -> optionalPositiveLong(
                json.get("requestedBy"),
                "requestedBy",
            )
        }
        val occurredAt = runCatching { Instant.parse(requiredString(json, "occurredAt")) }
            .getOrElse { error("occurredAt must be an RFC3339 instant") }
        return GithubRepoSettingCommand(
            envelope.operationId,
            envelope.idempotencyKey,
            commandType,
            envelope.repoId,
            labelAutoApply,
            requestedBy,
            occurredAt,
        )
    }

    private fun requiredString(json: ObjectNode, field: String): String =
        json.get(field)?.stringValue(null)?.takeIf(String::isNotBlank) ?: error("$field is required")

    private fun positiveLong(value: JsonNode?, field: String): Long {
        require(value != null && value.isIntegralNumber && value.canConvertToLong()) { "$field must be an integer" }
        val parsed = value.longValue()
        require(parsed > 0) { "$field must be positive" }
        return parsed
    }

    private fun optionalPositiveLong(value: JsonNode?, field: String): Long? = value?.takeUnless {
        it.isNull
    }?.let { positiveLong(it, field) }
}
