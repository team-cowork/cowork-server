package com.cowork.preference.domain.setting.repository.impl

import com.cowork.preference.domain.setting.model.GithubRepoSettingState
import com.cowork.preference.domain.setting.model.PreferenceSettingsUpdate
import com.cowork.preference.domain.setting.model.ResourceSettingState
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.repository.PreferenceRepository
import com.cowork.preference.global.json.readJsonObject
import io.vaxcer.core.Repository
import io.vaxcer.data.DatabaseClient
import io.vaxcer.data.Row
import io.vaxcer.data.SqlJson
import tools.jackson.databind.node.ObjectNode
import java.time.Instant

@Repository
internal class PreferenceRepositoryImpl(private val databaseClient: DatabaseClient) : PreferenceRepository {

    override suspend fun findSettings(resourceId: Long, resourceType: ResourceType): ResourceSettingState? =
        findSettings(resourceId, resourceType, forUpdate = false)

    override suspend fun findTeamSettingsForUpdate(teamId: Long): ResourceSettingState? =
        findSettings(teamId, ResourceType.TEAM, forUpdate = true)

    private suspend fun findSettings(
        resourceId: Long,
        resourceType: ResourceType,
        forUpdate: Boolean,
    ): ResourceSettingState? {
        val lock = if (forUpdate) " FOR UPDATE" else ""
        return databaseClient.sql(
            "SELECT resource_id, settings, state_occurred_at FROM resource_setting " +
                "WHERE resource_id = :resourceId AND resource_type = :resourceType::resource_type" + lock,
        ).bind("resourceId", resourceId).bind("resourceType", resourceType)
            .map { it.toResourceSettingState() }.oneOrNull()
    }

    override suspend fun upsertSettings(
        resourceId: Long,
        resourceType: ResourceType,
        settings: ObjectNode,
        fetchPreviousStatus: Boolean,
    ): PreferenceSettingsUpdate {
        val query = if (fetchPreviousStatus) {
            """
            WITH before_update AS (
                SELECT settings->>'status' AS prev_status
                FROM resource_setting
                WHERE resource_id = :resourceId AND resource_type = :resourceType::resource_type
            )
            INSERT INTO resource_setting (resource_id, resource_type, settings)
            VALUES (:resourceId, :resourceType::resource_type, :settings::jsonb)
            ON CONFLICT (resource_id, resource_type)
            DO UPDATE SET settings = resource_setting.settings || EXCLUDED.settings
            RETURNING settings, updated_at, state_occurred_at,
                (SELECT prev_status FROM before_update LIMIT 1) AS previous_status
            """.trimIndent()
        } else {
            """
            INSERT INTO resource_setting (resource_id, resource_type, settings)
            VALUES (:resourceId, :resourceType::resource_type, :settings::jsonb)
            ON CONFLICT (resource_id, resource_type)
            DO UPDATE SET settings = resource_setting.settings || EXCLUDED.settings
            RETURNING settings, updated_at, state_occurred_at, NULL::text AS previous_status
            """.trimIndent()
        }
        return databaseClient.sql(query).bind("resourceId", resourceId).bind("resourceType", resourceType)
            .bind("settings", settings.toString()).map { it.toSettingsUpdate() }.one()
    }

    override suspend fun upsertGithubRepoSettings(repoId: Long, settings: ObjectNode): PreferenceSettingsUpdate =
        databaseClient.sql(
            """
            WITH removed_tombstone AS (
                DELETE FROM tb_github_repo_setting_tombstones
                WHERE repo_id = :repoId
                RETURNING source_occurred_at
            ),
            next_state AS (
                SELECT GREATEST(
                    clock_timestamp(),
                    COALESCE(
                        (SELECT source_occurred_at + INTERVAL '1 microsecond' FROM removed_tombstone),
                        '-infinity'::timestamptz
                    )
                ) AS state_occurred_at
            )
            INSERT INTO resource_setting (resource_id, resource_type, settings, state_occurred_at)
            SELECT :repoId, 'GITHUB_REPO'::resource_type, :settings::jsonb, state_occurred_at
            FROM next_state
            ON CONFLICT (resource_id, resource_type)
            DO UPDATE SET
                settings = resource_setting.settings || EXCLUDED.settings,
                state_occurred_at = EXCLUDED.state_occurred_at
            RETURNING settings, updated_at, state_occurred_at, NULL::text AS previous_status
            """.trimIndent(),
        ).bind("repoId", repoId).bind("settings", settings.toString()).map { it.toSettingsUpdate() }.one()

    override suspend fun findGithubRepoSettingPage(afterRepoId: Long, limit: Int): List<GithubRepoSettingState> =
        databaseClient.sql(
            """
            WITH active_states AS (
                SELECT resource_id AS repo_id, settings, state_occurred_at
                FROM resource_setting
                WHERE resource_type = 'GITHUB_REPO' AND resource_id > :afterRepoId
                ORDER BY resource_id
                LIMIT :limit
                FOR SHARE
            ),
            deleted_states AS (
                SELECT repo_id, NULL::jsonb AS settings, source_occurred_at AS state_occurred_at
                FROM tb_github_repo_setting_tombstones
                WHERE repo_id > :afterRepoId
                ORDER BY repo_id
                LIMIT :limit
                FOR SHARE
            ),
            latest_states AS (
                SELECT repo_id, settings, state_occurred_at FROM active_states
                UNION ALL
                SELECT repo_id, settings, state_occurred_at FROM deleted_states
            )
            SELECT repo_id, settings, state_occurred_at
            FROM latest_states
            ORDER BY repo_id
            LIMIT :limit
            """.trimIndent(),
        ).bind("afterRepoId", afterRepoId).bind("limit", limit).map { row ->
            GithubRepoSettingState(
                repoId = row.get("repo_id"),
                settings = row.getOrNull<SqlJson>("settings")?.let { readJsonObject(it.text) },
                stateOccurredAt = row.get("state_occurred_at"),
            )
        }.list()

    override suspend fun deleteGithubRepoSettings(repoId: Long): Instant = databaseClient.sql(
        """
            WITH deleted_setting AS (
                DELETE FROM resource_setting
                WHERE resource_id = :repoId AND resource_type = 'GITHUB_REPO'
                RETURNING state_occurred_at
            ),
            next_tombstone AS (
                SELECT GREATEST(
                    clock_timestamp(),
                    COALESCE(
                        (SELECT state_occurred_at + INTERVAL '1 microsecond' FROM deleted_setting),
                        '-infinity'::timestamptz
                    ),
                    COALESCE(
                        (
                            SELECT source_occurred_at + INTERVAL '1 microsecond'
                            FROM tb_github_repo_setting_tombstones
                            WHERE repo_id = :repoId
                        ),
                        '-infinity'::timestamptz
                    )
                ) AS source_occurred_at
            )
            INSERT INTO tb_github_repo_setting_tombstones (repo_id, source_occurred_at)
            SELECT :repoId, source_occurred_at FROM next_tombstone
            ON CONFLICT (repo_id) DO UPDATE SET
                source_occurred_at = GREATEST(
                    EXCLUDED.source_occurred_at,
                    tb_github_repo_setting_tombstones.source_occurred_at + INTERVAL '1 microsecond',
                    clock_timestamp()
                )
            RETURNING source_occurred_at AS state_occurred_at
        """.trimIndent(),
    ).bind("repoId", repoId).mapTo<Instant>().one()

    override suspend fun findExpiredAccountStatuses(): List<Pair<Long, String>> = databaseClient.sql(
        """
            SELECT resource_id, settings->>'status' AS status
            FROM resource_setting
            WHERE resource_type = 'ACCOUNT'
              AND settings->>'status' IS NOT NULL
              AND settings->>'status_expires_at' IS NOT NULL
              AND (settings->>'status_expires_at')::timestamptz <= now()
            FOR UPDATE
        """.trimIndent(),
    ).map { it.get<Long>("resource_id") to it.get<String>("status") }.list()

    override suspend fun clearExpiredStatuses(resourceIds: List<Long>): List<ResourceSettingState> {
        if (resourceIds.isEmpty()) return emptyList()
        return databaseClient.sql(
            """
            UPDATE resource_setting
            SET settings = settings - 'status' - 'status_expires_at'
            WHERE resource_id IN (:resourceIds) AND resource_type = 'ACCOUNT'
            RETURNING resource_id, settings, state_occurred_at
            """.trimIndent(),
        ).bind("resourceIds", resourceIds).map { it.toResourceSettingState() }.list()
    }

    override suspend fun findSettingStatePage(
        resourceType: ResourceType,
        afterResourceId: Long,
        limit: Int,
    ): List<ResourceSettingState> = databaseClient.sql(
        """
            SELECT resource_id, settings, state_occurred_at
            FROM resource_setting
            WHERE resource_type = :resourceType::resource_type AND resource_id > :afterResourceId
            ORDER BY resource_id
            LIMIT :limit
            FOR SHARE
        """.trimIndent(),
    ).bind("resourceType", resourceType).bind("afterResourceId", afterResourceId).bind("limit", limit)
        .map { it.toResourceSettingState() }.list()

    private fun Row.toSettingsUpdate() = PreferenceSettingsUpdate(
        settings = readJsonObject(get<SqlJson>("settings").text),
        previousStatus = getOrNull<String>("previous_status"),
        updatedAt = get("updated_at"),
        stateOccurredAt = get("state_occurred_at"),
    )

    private fun Row.toResourceSettingState() = ResourceSettingState(
        resourceId = get<Long>("resource_id"),
        settings = readJsonObject(get<SqlJson>("settings").text),
        stateOccurredAt = get<Instant>("state_occurred_at"),
    )
}
