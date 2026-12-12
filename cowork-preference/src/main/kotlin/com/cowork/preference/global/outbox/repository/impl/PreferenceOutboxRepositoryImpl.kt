package com.cowork.preference.global.outbox.repository.impl

import com.cowork.preference.global.json.jsonMapper
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.outbox.PreferenceOutboxDispatchResult
import com.cowork.preference.global.outbox.PreferenceOutboxOrdering
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import io.vaxcer.core.Repository
import io.vaxcer.data.DatabaseClient
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.time.ZoneOffset

@Repository
class PreferenceOutboxRepositoryImpl(private val databaseClient: DatabaseClient) : PreferenceOutboxRepository {

    override suspend fun enqueue(event: PreferenceEvent) {
        require(event.topic.isNotBlank()) { "topic must not be blank" }
        require(event.key.isNotBlank()) { "record key must not be blank" }
        databaseClient.sql(
            """
            INSERT INTO tb_preference_event_outbox
                (topic, record_key, payload, occurred_at, partition_id)
            VALUES ($1, $2, $3::jsonb, $4, $5)
            """.trimIndent(),
        ).bind(0, event.topic).bind(1, event.key).bind(2, event.payload.toString())
            .bind(3, event.occurredAt.atOffset(ZoneOffset.UTC)).bindNullable(4, event.partition).execute()
    }

    override suspend fun enqueueAll(events: Iterable<PreferenceEvent>) {
        events.forEach { enqueue(it) }
    }

    override suspend fun dispatchNextIfLeader(
        publish: suspend (PreferenceEvent) -> Unit,
    ): PreferenceOutboxDispatchResult = databaseClient.transactional {
        val leader = databaseClient.sql("SELECT pg_try_advisory_xact_lock($1)")
            .bind(0, PreferenceOutboxOrdering.LOCK_ID).mapTo<Boolean>().one()
        if (!leader) return@transactional PreferenceOutboxDispatchResult.BUSY
        val pending = loadNext() ?: return@transactional PreferenceOutboxDispatchResult.EMPTY
        publish(pending.event)
        val updated = databaseClient.sql(
            """
                UPDATE tb_preference_event_outbox
                SET published_at = now()
                WHERE id = $1 AND published_at IS NULL
            """.trimIndent(),
        ).bind(0, pending.id).execute()
        check(updated == 1L) { "outbox record was concurrently published" }
        PreferenceOutboxDispatchResult.PUBLISHED
    }

    override suspend fun deletePublishedBefore(cutoff: Instant): Long = databaseClient.sql(
        "DELETE FROM tb_preference_event_outbox WHERE published_at < $1",
    ).bind(0, cutoff.atOffset(ZoneOffset.UTC)).execute()

    private suspend fun loadNext(): PendingEvent? = databaseClient.sql(
        """
        SELECT id, topic, partition_id, record_key, payload::text AS payload, occurred_at
        FROM tb_preference_event_outbox
        WHERE published_at IS NULL
        ORDER BY id
        LIMIT 1
        FOR UPDATE
        """.trimIndent(),
    ).map { row ->
        PendingEvent(
            id = row.get<Long>("id"),
            event = PreferenceEvent(
                topic = row.get<String>("topic"),
                key = row.get<String>("record_key"),
                payload = decodePayload(row.get<String>("payload")),
                occurredAt = row.get<Instant>("occurred_at"),
                partition = row.getOrNull<Int>("partition_id"),
            ),
        )
    }.oneOrNull()

    private fun decodePayload(payload: String): ObjectNode {
        val json = payload.trim()
        return if (json.startsWith('"')) {
            readJsonObject(jsonMapper.readValue(json, String::class.java))
        } else {
            readJsonObject(json)
        }
    }

    private data class PendingEvent(val id: Long, val event: PreferenceEvent)
}
