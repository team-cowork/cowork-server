package com.cowork.preference.global.outbox.repository

import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.outbox.PreferenceOutboxDispatchResult
import java.time.Instant

interface PreferenceOutboxRepository {
    suspend fun enqueue(event: PreferenceEvent)

    suspend fun enqueueAll(events: Iterable<PreferenceEvent>)

    suspend fun dispatchNextIfLeader(publish: suspend (PreferenceEvent) -> Unit): PreferenceOutboxDispatchResult

    suspend fun deletePublishedBefore(cutoff: Instant): Long
}
