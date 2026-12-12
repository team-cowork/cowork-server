package com.cowork.preference.domain.setting.repository

import com.cowork.preference.domain.setting.model.GithubRepoSettingState
import com.cowork.preference.domain.setting.model.PreferenceSettingsUpdate
import com.cowork.preference.domain.setting.model.ResourceSettingState
import com.cowork.preference.domain.setting.model.ResourceType
import tools.jackson.databind.node.ObjectNode
import java.time.Instant

interface PreferenceRepository {
    suspend fun findSettings(resourceId: Long, resourceType: ResourceType): ResourceSettingState?

    suspend fun findTeamSettingsForUpdate(teamId: Long): ResourceSettingState?

    suspend fun upsertSettings(
        resourceId: Long,
        resourceType: ResourceType,
        settings: ObjectNode,
        fetchPreviousStatus: Boolean = false,
    ): PreferenceSettingsUpdate

    suspend fun upsertGithubRepoSettings(repoId: Long, settings: ObjectNode): PreferenceSettingsUpdate

    suspend fun findGithubRepoSettingPage(afterRepoId: Long, limit: Int): List<GithubRepoSettingState>

    suspend fun deleteGithubRepoSettings(repoId: Long): Instant

    /** status_expires_at이 현재 시각보다 이전인 ACCOUNT 설정 목록 조회 */
    suspend fun findExpiredAccountStatuses(): List<Pair<Long, String>>

    /** status_expires_at 및 status 필드를 배치 제거 (만료 후 클리어) */
    suspend fun clearExpiredStatuses(resourceIds: List<Long>): List<ResourceSettingState>

    suspend fun findSettingStatePage(
        resourceType: ResourceType,
        afterResourceId: Long,
        limit: Int,
    ): List<ResourceSettingState>
}
