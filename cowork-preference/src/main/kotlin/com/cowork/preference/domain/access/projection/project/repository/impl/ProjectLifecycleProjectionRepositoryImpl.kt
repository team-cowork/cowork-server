package com.cowork.preference.domain.access.projection.project.repository.impl

import com.cowork.preference.domain.access.projection.project.entity.ProjectLifecycleProjection
import com.cowork.preference.domain.access.projection.project.model.ProjectLifecycleEvent
import com.cowork.preference.domain.access.projection.project.repository.ProjectLifecycleProjectionRepository
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import java.time.ZoneOffset

@Repository
internal class ProjectLifecycleProjectionRepositoryImpl(private val databaseClient: DatabaseClient) :
    ProjectLifecycleProjectionRepository {
    private val projections = databaseClient.table(
        "tb_project_lifecycle_projections",
        ProjectLifecycleProjection::projectId,
    )

    override suspend fun apply(event: ProjectLifecycleEvent): Boolean {
        val rows = databaseClient.sql(
            """
            INSERT INTO tb_project_lifecycle_projections (project_id, team_id, deleted, source_occurred_at, created_by, is_private)
            VALUES ($1, $2, $3, $4, $5, $6)
            ON CONFLICT (project_id)
            DO UPDATE SET
                team_id = EXCLUDED.team_id,
                created_by = COALESCE(EXCLUDED.created_by, tb_project_lifecycle_projections.created_by),
                deleted = EXCLUDED.deleted,
                is_private = CASE WHEN EXCLUDED.source_occurred_at = tb_project_lifecycle_projections.source_occurred_at
                    THEN tb_project_lifecycle_projections.is_private OR EXCLUDED.is_private ELSE EXCLUDED.is_private END,
                source_occurred_at = EXCLUDED.source_occurred_at
            WHERE EXCLUDED.source_occurred_at > tb_project_lifecycle_projections.source_occurred_at
               OR (
                    EXCLUDED.source_occurred_at = tb_project_lifecycle_projections.source_occurred_at
                    AND ((EXCLUDED.deleted = TRUE AND tb_project_lifecycle_projections.deleted = FALSE)
                         OR (EXCLUDED.deleted = tb_project_lifecycle_projections.deleted AND (
                             (tb_project_lifecycle_projections.created_by IS NULL AND EXCLUDED.created_by IS NOT NULL)
                             OR (EXCLUDED.is_private AND NOT tb_project_lifecycle_projections.is_private))))
               )
            """.trimIndent(),
        )
            .bind(0, event.projectId)
            .bind(1, event.teamId)
            .bind(2, event.deleted)
            .bind(3, event.occurredAt.atOffset(ZoneOffset.UTC))
            .bindNullable(4, event.createdBy)
            .bind(5, event.isPrivate)
            .execute()
        return rows == 1L
    }

    override suspend fun findById(projectId: Long): ProjectLifecycleProjection? = projections.findById(projectId)
}
