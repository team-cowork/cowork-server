package com.cowork.preference.domain.setting.service

import com.cowork.preference.domain.setting.cache.PreferenceCache
import com.cowork.preference.domain.setting.cache.VersionedSettings
import com.cowork.preference.domain.setting.event.SettingEvents
import com.cowork.preference.domain.setting.model.ResourceSettingState
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.model.SettingSchema
import com.cowork.preference.domain.setting.repository.PreferenceRepository
import com.cowork.preference.global.outbox.PreferenceOutboxRepository
import io.vertx.core.json.JsonObject
import io.vertx.sqlclient.SqlClient
import java.time.Instant
import java.util.UUID

class PreferenceService internal constructor(
    private val repository: PreferenceRepository,
    private val cache: PreferenceCache,
    private val outboxRepository: PreferenceOutboxRepository,
    private val teamAgentPolicyConfirmation: TeamAgentPolicyConfirmation,
) {

    suspend fun getSettings(resourceType: ResourceType, resourceId: Long): JsonObject {
        cache.getSettings(resourceType, resourceId)?.let { return normalizeSettings(resourceType, it) }
        val stored = versioned(resourceType, repository.findSettings(resourceId, resourceType))
        cache.populateSettings(resourceType, resourceId, stored)
        return stored.settings
    }

    suspend fun updateSettings(resourceType: ResourceType, resourceId: Long, raw: JsonObject): Result<JsonObject> {
        if (resourceType == ResourceType.TEXT_CHANNEL && raw.containsKey("webhook")) {
            return Result.failure(IllegalArgumentException("웹훅 설정은 웹훅 관리 API에서 변경해야 합니다."))
        }
        val filtered = SettingSchema.filter(resourceType, raw)
        val validationTarget = validationTarget(resourceType, resourceId, filtered)
        val validationError = SettingSchema.validate(resourceType, validationTarget)
        if (validationError != null) return Result.failure(IllegalArgumentException(validationError))

        val needPrevStatus = resourceType == ResourceType.ACCOUNT && filtered.containsKey("status")
        val attemptId = if (resourceType == ResourceType.TEAM && SettingSchema.hasAgentPolicy(filtered)) {
            UUID.randomUUID()
        } else {
            null
        }
        val updated = outboxRepository.inTransaction { connection ->
            if (attemptId != null) {
                val current = repository.findTeamSettingsForUpdate(connection, resourceId)
                if (current != null && filtered.all { current.settings.getValue(it.key) == it.value }) {
                    enqueueTeamSettings(connection, resourceId, current.settings, current.stateOccurredAt, attemptId)
                    return@inTransaction versioned(resourceType, current)
                }
            }

            val result = repository.upsertSettings(
                client = connection,
                resourceId = resourceId,
                resourceType = resourceType,
                settings = filtered,
                fetchPreviousStatus = needPrevStatus,
            )
            if (needPrevStatus) {
                outboxRepository.enqueue(
                    connection,
                    SettingEvents.statusChanged(
                        accountId = resourceId,
                        previousStatus = result.previousStatus,
                        newStatus = filtered.getString("status"),
                        reason = "MANUAL",
                        occurredAt = result.updatedAt,
                    ),
                )
            }
            when (resourceType) {
                ResourceType.ACCOUNT -> outboxRepository.enqueue(
                    connection,
                    SettingEvents.accountSettingState(
                        accountId = resourceId,
                        settings = result.settings,
                        occurredAt = result.stateOccurredAt,
                        snapshot = false,
                    ),
                )

                ResourceType.TEAM -> enqueueTeamSettings(
                    connection,
                    resourceId,
                    result.settings,
                    result.stateOccurredAt,
                    attemptId,
                )

                ResourceType.TEXT_CHANNEL -> outboxRepository.enqueue(
                    connection,
                    SettingEvents.textChannelSettingState(
                        channelId = resourceId,
                        settings = result.settings,
                        occurredAt = result.stateOccurredAt,
                        snapshot = false,
                    ),
                )

                ResourceType.VOICE_CHANNEL -> outboxRepository.enqueue(
                    connection,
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
                outboxRepository.enqueue(
                    connection,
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
        cache.setSettings(resourceType, resourceId, updated)

        if (attemptId != null) teamAgentPolicyConfirmation.awaitApplied(resourceId, attemptId, updated.version)
        return Result.success(updated.settings)
    }

    /**
     * 만료된 계정 상태를 지우고 지운 결과를 그 version으로 캐시에 기록한다. 만료된 계정 id를 반환한다.
     * key를 지우면 만료 전 값을 읽은 조회가 빈 key를 다시 채울 수 있으므로 무효화하지 않는다.
     */
    suspend fun clearExpiredStatuses(): List<Long> {
        val clearedStates = outboxRepository.inTransaction { connection ->
            val lockedExpired = repository.findExpiredAccountStatuses(connection)
            if (lockedExpired.isEmpty()) return@inTransaction emptyList()
            val clearedStates = repository.clearExpiredStatuses(connection, lockedExpired.map { it.first })
            val occurredAt = Instant.now()
            outboxRepository.enqueueAll(
                connection,
                clearedStates.map { state ->
                    SettingEvents.accountSettingState(
                        accountId = state.resourceId,
                        settings = state.settings,
                        occurredAt = state.stateOccurredAt,
                        snapshot = false,
                    )
                },
            )
            outboxRepository.enqueueAll(
                connection,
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
            cache.setSettings(ResourceType.ACCOUNT, state.resourceId, versioned(ResourceType.ACCOUNT, state))
        }
        return clearedStates.map { it.resourceId }
    }

    private suspend fun enqueueTeamSettings(
        client: SqlClient,
        teamId: Long,
        settings: JsonObject,
        version: Instant,
        attemptId: UUID?,
    ) {
        val event = SettingEvents.teamSettingState(teamId, settings, version, snapshot = false)
        if (attemptId != null) {
            event.payload.put("agentPolicyAttemptId", attemptId.toString())
                .put("agentPolicyAttemptExpiresAt", Instant.now().plusSeconds(60).toString())
        }
        outboxRepository.enqueue(client, event)
    }

    private suspend fun validationTarget(
        resourceType: ResourceType,
        resourceId: Long,
        filtered: JsonObject,
    ): JsonObject {
        if (resourceType != ResourceType.TEAM || !containsNicknameFormatSettings(filtered)) return filtered
        val merged = getSettings(resourceType, resourceId).copy()
        filtered.forEach { entry -> merged.put(entry.key, entry.value) }
        return merged
    }

    private fun containsNicknameFormatSettings(settings: JsonObject): Boolean =
        settings.containsKey(NICKNAME_FORMAT_ENFORCED) || settings.containsKey(NICKNAME_FORMAT_EXAMPLE)

    /** 행이 없으면 어떤 변경보다 오래된 version으로 기본값을 채워, 이후 변경의 기록을 막지 않게 한다. */
    private fun versioned(resourceType: ResourceType, state: ResourceSettingState?) =
        VersionedSettings(normalizeSettings(resourceType, state?.settings), state?.stateOccurredAt ?: Instant.EPOCH)

    private fun normalizeSettings(resourceType: ResourceType, settings: JsonObject?): JsonObject {
        val resolved = SettingSchema.applyDefaults(resourceType, settings)
        return when (resourceType) {
            ResourceType.TEXT_CHANNEL -> resolved.apply { remove("webhook") }
            ResourceType.GITHUB_REPO -> SettingSchema.filter(resourceType, resolved)
            else -> resolved
        }
    }

    companion object {
        private const val NICKNAME_FORMAT_ENFORCED = "nickname_format_enforced"
        private const val NICKNAME_FORMAT_EXAMPLE = "nickname_format_example"
    }
}
