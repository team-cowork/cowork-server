package com.cowork.preference.domain.setting.service

import com.cowork.preference.domain.setting.cache.PreferenceCache
import com.cowork.preference.domain.setting.cache.VersionedSettings
import com.cowork.preference.domain.setting.event.SettingEvents
import com.cowork.preference.domain.setting.model.ResourceSettingState
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.model.SettingSchema
import com.cowork.preference.domain.setting.repository.PreferenceRepository
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.vaxcer.core.Component
import java.time.Instant
import java.util.UUID

@Component
class PreferenceSettingsStore internal constructor(
    private val preferenceRepository: PreferenceRepository,
    private val preferenceCache: PreferenceCache,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
    private val teamAgentPolicyConfirmation: TeamAgentPolicyConfirmation,
) {

    suspend fun getSettings(resourceType: ResourceType, resourceId: Long): JsonObject {
        preferenceCache.getSettings(resourceType, resourceId)?.let { return normalizeSettings(resourceType, it) }
        val stored = versioned(resourceType, preferenceRepository.findSettings(resourceId, resourceType))
        preferenceCache.populateSettings(resourceType, resourceId, stored)
        return stored.settings
    }

    suspend fun updateSettings(resourceType: ResourceType, resourceId: Long, raw: JsonObject): Result<JsonObject> {
        if (resourceType == ResourceType.TEXT_CHANNEL && "webhook" in raw) {
            return Result.failure(IllegalArgumentException("웹훅 설정은 웹훅 관리 API에서 변경해야 합니다."))
        }
        val filtered = SettingSchema.filter(resourceType, raw)
        val validationTarget = validationTarget(resourceType, resourceId, filtered)
        val validationError = SettingSchema.validate(resourceType, validationTarget)
        if (validationError != null) return Result.failure(IllegalArgumentException(validationError))

        val needPrevStatus = resourceType == ResourceType.ACCOUNT && "status" in filtered
        val attemptId = if (resourceType == ResourceType.TEAM && SettingSchema.hasAgentPolicy(filtered)) {
            UUID.randomUUID()
        } else {
            null
        }
        val updated = preferenceTransactionManager.write {
            if (attemptId != null) {
                val current = preferenceRepository.findTeamSettingsForUpdate(resourceId)
                if (current != null &&
                    filtered.all { (key, value) -> current.settings[key] == value }
                ) {
                    enqueueTeamSettings(resourceId, current.settings, current.stateOccurredAt, attemptId)
                    return@write versioned(resourceType, current)
                }
            }

            val result = preferenceRepository.upsertSettings(
                resourceId = resourceId,
                resourceType = resourceType,
                settings = filtered,
                fetchPreviousStatus = needPrevStatus,
            )
            if (needPrevStatus) {
                preferenceOutboxRepository.enqueue(
                    SettingEvents.statusChanged(
                        accountId = resourceId,
                        previousStatus = result.previousStatus,
                        newStatus = filtered["status"].stringOrNull(),
                        reason = "MANUAL",
                        occurredAt = result.updatedAt,
                    ),
                )
            }
            when (resourceType) {
                ResourceType.ACCOUNT -> preferenceOutboxRepository.enqueue(
                    SettingEvents.accountSettingState(
                        accountId = resourceId,
                        settings = result.settings,
                        occurredAt = result.stateOccurredAt,
                        snapshot = false,
                    ),
                )

                ResourceType.TEAM -> enqueueTeamSettings(
                    resourceId,
                    result.settings,
                    result.stateOccurredAt,
                    attemptId,
                )

                ResourceType.TEXT_CHANNEL -> preferenceOutboxRepository.enqueue(
                    SettingEvents.textChannelSettingState(
                        channelId = resourceId,
                        settings = result.settings,
                        occurredAt = result.stateOccurredAt,
                        snapshot = false,
                    ),
                )

                ResourceType.VOICE_CHANNEL -> preferenceOutboxRepository.enqueue(
                    SettingEvents.voiceChannelSettingState(
                        channelId = resourceId,
                        settings = result.settings,
                        occurredAt = result.stateOccurredAt,
                        snapshot = false,
                    ),
                )

                else -> Unit
            }
            if (resourceType == ResourceType.GITHUB_REPO) {
                preferenceOutboxRepository.enqueue(
                    SettingEvents.githubRepoSettingState(
                        repoId = resourceId,
                        settings = result.settings,
                        occurredAt = result.stateOccurredAt,
                        snapshot = false,
                    ),
                )
            }
            VersionedSettings(normalizeSettings(resourceType, result.settings), result.stateOccurredAt)
        }
        preferenceCache.setSettings(resourceType, resourceId, updated)

        if (attemptId != null) teamAgentPolicyConfirmation.awaitApplied(resourceId, attemptId, updated.version)
        return Result.success(updated.settings)
    }

    /**
     * 만료된 계정 상태를 지우고 지운 결과를 그 version으로 캐시에 기록한다. 만료된 계정 id를 반환한다.
     * key를 지우면 만료 전 값을 읽은 조회가 빈 key를 다시 채울 수 있으므로 무효화하지 않는다.
     */
    suspend fun clearExpiredStatuses(): List<Long> {
        val clearedStates = preferenceTransactionManager.write {
            val lockedExpired = preferenceRepository.findExpiredAccountStatuses()
            if (lockedExpired.isEmpty()) return@write emptyList()
            val clearedStates = preferenceRepository.clearExpiredStatuses(lockedExpired.map { it.first })
            val occurredAt = Instant.now()
            preferenceOutboxRepository.enqueueAll(
                clearedStates.map { state ->
                    SettingEvents.accountSettingState(
                        accountId = state.resourceId,
                        settings = state.settings,
                        occurredAt = state.stateOccurredAt,
                        snapshot = false,
                    )
                },
            )
            preferenceOutboxRepository.enqueueAll(
                lockedExpired.map { (accountId, previousStatus) ->
                    SettingEvents.statusChanged(
                        accountId = accountId,
                        previousStatus = previousStatus,
                        newStatus = null,
                        reason = "EXPIRED",
                        occurredAt = occurredAt,
                    )
                },
            )
            clearedStates
        }
        clearedStates.forEach { state ->
            preferenceCache.setSettings(ResourceType.ACCOUNT, state.resourceId, versioned(ResourceType.ACCOUNT, state))
        }
        return clearedStates.map { it.resourceId }
    }

    private suspend fun enqueueTeamSettings(teamId: Long, settings: JsonObject, version: Instant, attemptId: UUID?) {
        val event = SettingEvents.teamSettingState(teamId, settings, version, snapshot = false)
        val attempt = if (attemptId == null) {
            emptyMap()
        } else {
            mapOf(
                "agentPolicyAttemptId" to JsonPrimitive(attemptId.toString()),
                "agentPolicyAttemptExpiresAt" to JsonPrimitive(Instant.now().plusSeconds(60).toString()),
            )
        }
        preferenceOutboxRepository.enqueue(event.copy(payload = JsonObject(event.payload + attempt)))
    }

    private suspend fun validationTarget(
        resourceType: ResourceType,
        resourceId: Long,
        filtered: JsonObject,
    ): JsonObject {
        if (resourceType != ResourceType.TEAM || !containsNicknameFormatSettings(filtered)) return filtered
        return JsonObject(getSettings(resourceType, resourceId) + filtered)
    }

    private fun containsNicknameFormatSettings(settings: JsonObject): Boolean =
        NICKNAME_FORMAT_ENFORCED in settings || NICKNAME_FORMAT_EXAMPLE in settings

    /** 행이 없으면 어떤 변경보다 오래된 version으로 기본값을 채워, 이후 변경의 기록을 막지 않게 한다. */
    private fun versioned(resourceType: ResourceType, state: ResourceSettingState?) =
        VersionedSettings(normalizeSettings(resourceType, state?.settings), state?.stateOccurredAt ?: Instant.EPOCH)

    private fun normalizeSettings(resourceType: ResourceType, settings: JsonObject?): JsonObject {
        val resolved = SettingSchema.applyDefaults(resourceType, settings)
        return when (resourceType) {
            ResourceType.TEXT_CHANNEL -> JsonObject(resolved - "webhook")
            ResourceType.GITHUB_REPO -> SettingSchema.filter(resourceType, resolved)
            else -> resolved
        }
    }

    companion object {
        private const val NICKNAME_FORMAT_ENFORCED = "nickname_format_enforced"
        private const val NICKNAME_FORMAT_EXAMPLE = "nickname_format_example"
    }
}
