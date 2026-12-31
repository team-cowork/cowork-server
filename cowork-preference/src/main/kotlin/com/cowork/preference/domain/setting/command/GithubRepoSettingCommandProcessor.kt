package com.cowork.preference.domain.setting.command

import com.cowork.preference.domain.setting.cache.PreferenceCache
import com.cowork.preference.domain.setting.cache.VersionedSettings
import com.cowork.preference.domain.setting.command.entity.ProcessedGithubRepoSettingCommand
import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommand
import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommandEnvelope
import com.cowork.preference.domain.setting.command.model.GithubRepoSettingCommandType
import com.cowork.preference.domain.setting.command.repository.GithubRepoSettingCommandInboxRepository
import com.cowork.preference.domain.setting.event.SettingEvents
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.model.SettingSchema
import com.cowork.preference.domain.setting.repository.PreferenceRepository
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.vaxcer.core.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

@Component
class GithubRepoSettingCommandProcessor(
    private val preferenceRepository: PreferenceRepository,
    private val githubRepoSettingCommandInboxRepository: GithubRepoSettingCommandInboxRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
    private val preferenceCache: PreferenceCache,
) {
    suspend fun process(command: GithubRepoSettingCommand) {
        val cacheAction = preferenceTransactionManager.write {
            val matches = githubRepoSettingCommandInboxRepository.findMatches(command)
            matches.byOperationId?.let { existing ->
                return@write if (existing.matches(command)) {
                    replay(command.operationId, existing)
                } else {
                    enqueueFailure(
                        command.operationId,
                        command.idempotencyKey,
                        command.repoId,
                        "OPERATION_ID_REUSED",
                        "operationId was already used for a different request",
                    )
                    CacheAction.None
                }
            }
            matches.byIdempotencyKey?.let { existing ->
                return@write if (existing.matches(command)) {
                    replay(command.operationId, existing)
                } else {
                    enqueueFailure(
                        command.operationId,
                        command.idempotencyKey,
                        command.repoId,
                        "IDEMPOTENCY_KEY_REUSED",
                        "Idempotency-Key was already used for a different request",
                    )
                    CacheAction.None
                }
            }

            when (command.commandType) {
                GithubRepoSettingCommandType.UPDATE -> applyUpdate(command)
                GithubRepoSettingCommandType.DELETE -> applyDelete(command)
            }
        }
        when (cacheAction) {
            is CacheAction.Set -> preferenceCache.setSettings(
                ResourceType.GITHUB_REPO,
                command.repoId,
                cacheAction.settings,
            )

            CacheAction.None -> Unit
        }
    }

    suspend fun rejectInvalid(
        envelope: GithubRepoSettingCommandEnvelope,
        quarantineRecord: CommandQuarantineRecord,
        reason: String,
    ) {
        preferenceTransactionManager.write {
            if (!githubRepoSettingCommandInboxRepository.quarantine(quarantineRecord)) return@write
            enqueueFailure(
                envelope.operationId,
                envelope.idempotencyKey,
                envelope.repoId,
                "INVALID_COMMAND",
                normalizedErrorMessage(reason),
            )
        }
    }

    private suspend fun replay(operationId: String, existing: ProcessedGithubRepoSettingCommand): CacheAction =
        when (existing.commandType) {
            GithubRepoSettingCommandType.UPDATE -> {
                val stored = requireNotNull(existing.result) { "UPDATE inbox result is missing" }
                val result = JsonObject(stored + ("operationId" to JsonPrimitive(operationId)))
                val occurredAt = Instant.parse(result["occurredAt"].stringOrNull())
                preferenceOutboxRepository.enqueue(
                    SettingEvents.githubRepoSettingResult(operationId, result, occurredAt),
                )
                currentState(existing.repoId)
            }

            GithubRepoSettingCommandType.DELETE -> {
                require(existing.result == null) { "DELETE inbox must not contain a result" }
                currentState(existing.repoId)
            }
        }

    /**
     * 재처리 시 처음 처리 뒤의 캐시 기록이 빠졌을 수 있으므로 현재 DB 상태를 그 version으로 기록한다.
     * 처리된 명령은 설정 행이나 tombstone을 남기므로 상태가 없으면 기록할 값도 없다.
     */
    private suspend fun currentState(repoId: Long): CacheAction {
        val state = preferenceRepository.findGithubRepoSettingPage(afterRepoId = repoId - 1, limit = 1)
            .singleOrNull()
            ?.takeIf { it.repoId == repoId }
            ?: return CacheAction.None
        return cacheState(state.settings, state.stateOccurredAt)
    }

    /** 삭제된 설정(null)은 조회와 같은 기본값으로 기록해, 삭제 전 값을 늦게 채우는 조회를 version으로 막는다. */
    private fun cacheState(settings: JsonObject?, stateOccurredAt: Instant) = CacheAction.Set(
        VersionedSettings(
            SettingSchema.resolve(ResourceType.GITHUB_REPO, settings),
            stateOccurredAt,
        ),
    )

    private suspend fun enqueueFailure(
        operationId: String,
        idempotencyKey: String,
        repoId: Long,
        code: String,
        message: String,
    ) {
        val occurredAt = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val result = buildJsonObject {
            put("schemaVersion", 1)
            put("operationId", operationId)
            put("idempotencyKey", idempotencyKey)
            put("repoId", repoId)
            put("status", "FAILED")
            put("settings", JsonNull)
            putJsonObject("error") {
                put("code", code)
                put("message", normalizedErrorMessage(message))
            }
            put("stateOccurredAt", JsonNull)
            put("occurredAt", occurredAt.toString())
        }
        preferenceOutboxRepository.enqueue(
            SettingEvents.githubRepoSettingResult(operationId, result, occurredAt),
        )
    }

    private fun ProcessedGithubRepoSettingCommand.matches(command: GithubRepoSettingCommand): Boolean =
        idempotencyKey == command.idempotencyKey &&
            commandType == command.commandType &&
            repoId == command.repoId &&
            requestedBy == command.requestedBy &&
            labelAutoApply == command.labelAutoApply

    private fun normalizedErrorMessage(message: String): String =
        message.ifBlank { "invalid command" }.take(MAX_GITHUB_ERROR_MESSAGE_LENGTH)

    private suspend fun applyUpdate(command: GithubRepoSettingCommand): CacheAction.Set {
        val labelAutoApply = requireNotNull(command.labelAutoApply) { "UPDATE label_auto_apply is required" }
        val update = preferenceRepository.upsertGithubRepoSettings(
            repoId = command.repoId,
            settings = buildJsonObject { put("label_auto_apply", labelAutoApply) },
        )
        val normalizedSettings = SettingSchema.resolve(ResourceType.GITHUB_REPO, update.settings)
        val state = SettingEvents.githubRepoSettingState(
            repoId = command.repoId,
            settings = normalizedSettings,
            occurredAt = update.stateOccurredAt,
            snapshot = false,
        )
        val occurredAt = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val result = buildJsonObject {
            put("schemaVersion", 1)
            put("operationId", command.operationId)
            put("idempotencyKey", command.idempotencyKey)
            put("repoId", command.repoId)
            put("status", "SUCCEEDED")
            put("settings", normalizedSettings)
            put("error", JsonNull)
            put("stateOccurredAt", update.stateOccurredAt.toString())
            put("occurredAt", occurredAt.toString())
        }
        preferenceOutboxRepository.enqueue(state)
        preferenceOutboxRepository.enqueue(
            SettingEvents.githubRepoSettingResult(command.operationId, result, occurredAt),
        )
        githubRepoSettingCommandInboxRepository.insert(command, result)
        return CacheAction.Set(VersionedSettings(normalizedSettings, update.stateOccurredAt))
    }

    private suspend fun applyDelete(command: GithubRepoSettingCommand): CacheAction {
        require(command.labelAutoApply == null) { "DELETE settings must be absent" }
        val stateOccurredAt = preferenceRepository.deleteGithubRepoSettings(command.repoId)
        preferenceOutboxRepository.enqueue(
            SettingEvents.githubRepoSettingState(
                repoId = command.repoId,
                settings = null,
                occurredAt = stateOccurredAt,
                snapshot = false,
            ),
        )
        githubRepoSettingCommandInboxRepository.insert(command, null)
        return cacheState(null, stateOccurredAt)
    }

    private sealed interface CacheAction {
        data class Set(val settings: VersionedSettings) : CacheAction
        data object None : CacheAction
    }

    private companion object {
        const val MAX_GITHUB_ERROR_MESSAGE_LENGTH = 500
    }
}
