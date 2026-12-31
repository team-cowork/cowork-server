package com.cowork.preference.domain.access.projection.dm.repository.impl

import com.cowork.preference.domain.access.projection.dm.model.DmParticipantEvent
import com.cowork.preference.domain.access.projection.dm.repository.DmParticipantProjectionRepository
import kotlinx.coroutines.flow.singleOrNull
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import java.time.ZoneOffset

@Repository
internal class DmParticipantProjectionRepositoryImpl(private val databaseClient: DatabaseClient) :
    DmParticipantProjectionRepository {
    private val participants = databaseClient.table(
        "tb_dm_participant_projections",
        primaryKey = listOf(DmParticipant::channelId, DmParticipant::accountId),
    )

    override suspend fun apply(event: DmParticipantEvent): Boolean {
        val rows = databaseClient.sql(
            """
            INSERT INTO tb_dm_participant_projections (channel_id, account_id, deleted, source_occurred_at)
            VALUES ($1, $2, $3, $4)
            ON CONFLICT (channel_id, account_id)
            DO UPDATE SET
                deleted = EXCLUDED.deleted,
                source_occurred_at = EXCLUDED.source_occurred_at
            WHERE EXCLUDED.source_occurred_at > tb_dm_participant_projections.source_occurred_at
               OR (
                    EXCLUDED.source_occurred_at = tb_dm_participant_projections.source_occurred_at
                    AND EXCLUDED.deleted = TRUE
                    AND tb_dm_participant_projections.deleted = FALSE
               )
            """.trimIndent(),
        )
            .bind(0, event.channelId)
            .bind(1, event.userId)
            .bind(2, event.deleted)
            .bind(3, event.occurredAt.atOffset(ZoneOffset.UTC))
            .execute()
        return rows == 1L
    }

    override suspend fun isActiveParticipant(channelId: Long, accountId: Long): Boolean = participants.find {
        where(DmParticipant::channelId, channelId)
        where(DmParticipant::accountId, accountId)
        where(DmParticipant::deleted, false)
    }.singleOrNull() != null

    private data class DmParticipant(val channelId: Long, val accountId: Long, val deleted: Boolean)
}
