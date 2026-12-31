package com.cowork.preference.domain.setting.command

import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommand
import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommandEnvelope
import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommandType
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.integerOrNull
import com.cowork.preference.global.json.orNull
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.json.wholeIntOrNull
import com.cowork.preference.global.messaging.command.model.CommandDecision
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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

    private fun envelope(json: JsonObject): GithubRepoSettingCommandEnvelope {
        val operationId = requiredString(json, "operationId")
        require(runCatching { UUID.fromString(operationId) }.isSuccess) { "operationId must be a UUID" }
        val idempotencyKey = requiredString(json, "idempotencyKey")
        require(idempotencyKey.length <= 128) { "idempotencyKey is too long" }
        val repoId = positiveLong(json["repoId"], "repoId")
        return GithubRepoSettingCommandEnvelope(operationId, idempotencyKey, repoId)
    }

    private fun command(
        key: String?,
        json: JsonObject,
        envelope: GithubRepoSettingCommandEnvelope,
    ): GithubRepoSettingCommand {
        require(json["schemaVersion"].wholeIntOrNull() == 1) { "unsupported schemaVersion" }
        val commandType = runCatching {
            GithubRepoSettingCommandType.valueOf(requiredString(json, "commandType"))
        }.getOrElse { error("unsupported commandType") }
        require(key == envelope.repoId.toString()) { "record key must equal repoId" }
        val settings = json["settings"].orNull()
        val labelAutoApply = when (commandType) {
            GithubRepoSettingCommandType.UPDATE -> {
                val settingsObject = settings as? JsonObject ?: error("UPDATE settings is required")
                require(settingsObject.keys == setOf("label_auto_apply")) {
                    "UPDATE settings contract is invalid"
                }
                settingsObject["label_auto_apply"].booleanOrNull()
                    ?: error("label_auto_apply must be boolean")
            }

            GithubRepoSettingCommandType.DELETE -> {
                require(settings == null) { "DELETE settings must be null or absent" }
                null
            }
        }
        val requestedBy = when (commandType) {
            GithubRepoSettingCommandType.UPDATE -> positiveLong(
                json["requestedBy"],
                "requestedBy",
            )

            GithubRepoSettingCommandType.DELETE -> optionalPositiveLong(
                json["requestedBy"],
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

    private fun requiredString(json: JsonObject, field: String): String =
        json[field].stringOrNull()?.takeIf(String::isNotBlank) ?: error("$field is required")

    private fun positiveLong(value: JsonElement?, field: String): Long {
        val parsed = requireNotNull(value.integerOrNull()) { "$field must be an integer" }
        require(parsed > 0) { "$field must be positive" }
        return parsed
    }

    private fun optionalPositiveLong(value: JsonElement?, field: String): Long? =
        value.orNull()?.let { positiveLong(it, field) }
}
