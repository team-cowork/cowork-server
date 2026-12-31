package com.cowork.preference.domain.access.projection.channel.repository.impl

import com.cowork.preference.domain.access.projection.channel.entity.ChannelLifecycleProjection
import com.cowork.preference.domain.access.projection.channel.model.ChannelLifecycleEvent
import com.cowork.preference.domain.access.projection.channel.repository.ChannelLifecycleProjectionRepository
import kotlinx.coroutines.flow.singleOrNull
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import java.time.ZoneOffset

@Repository
internal class ChannelLifecycleProjectionRepositoryImpl(private val databaseClient: DatabaseClient) :
    ChannelLifecycleProjectionRepository {
    private val projections = databaseClient.table(
        "tb_channel_lifecycle_projections",
        ChannelLifecycleProjection::channelId,
    )

    override suspend fun apply(event: ChannelLifecycleEvent): Boolean {
        val rows = databaseClient.sql(
            """
            INSERT INTO tb_channel_lifecycle_projections
                (channel_id, team_id, deleted, is_private, source_occurred_at, channel_type, archived)
            VALUES ($1, $2, $3, $4, $5, $6, $7)
            ON CONFLICT (channel_id)
            DO UPDATE SET
                team_id = EXCLUDED.team_id,
                deleted = EXCLUDED.deleted,
                is_private = EXCLUDED.is_private,
                archived = EXCLUDED.archived,
                channel_type = EXCLUDED.channel_type,
                source_occurred_at = EXCLUDED.source_occurred_at,
                updated_at = now()
            WHERE (EXCLUDED.deleted OR NOT tb_channel_lifecycle_projections.deleted)
              AND (
                    EXCLUDED.source_occurred_at > tb_channel_lifecycle_projections.source_occurred_at
                    OR (
                        EXCLUDED.source_occurred_at = tb_channel_lifecycle_projections.source_occurred_at
                        AND EXCLUDED.deleted
                        AND NOT tb_channel_lifecycle_projections.deleted
                    )
              )
            """.trimIndent(),
        )
            .bind(0, event.channelId)
            .bindNullable(1, event.teamId)
            .bind(2, event.deleted)
            .bind(3, event.isPrivate)
            .bind(4, event.occurredAt.atOffset(ZoneOffset.UTC))
            .bind(5, event.channelType)
            .bind(6, event.archived)
            .execute()
        return rows == 1L
    }

    override suspend fun findForUpdate(channelId: Long): ChannelLifecycleProjection? = projections.find {
        where(ChannelLifecycleProjection::channelId, channelId)
        forUpdate()
    }.singleOrNull()

    override suspend fun findById(channelId: Long): ChannelLifecycleProjection? = projections.findById(channelId)
}
