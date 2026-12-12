package com.cowork.preference.global.outbox

import com.cowork.preference.global.coroutine.runCatchingCancellable
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import io.vaxcer.core.ApplicationWorker
import io.vaxcer.core.Configuration
import io.vaxcer.core.Vaxel
import io.vaxcer.data.kafka.KafkaPublisher
import io.vaxcer.fixedDelayWorker
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.kafka.clients.producer.ProducerRecord
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

@Configuration
class PreferenceOutboxDispatcher(
    private val repository: PreferenceOutboxRepository,
    private val kafkaPublisher: KafkaPublisher,
) {
    @Vaxel
    fun outboxDispatchWorker(): ApplicationWorker = fixedDelayWorker("preference-outbox-dispatch", 250.milliseconds) {
        drainAvailableRecords()
    }

    @Vaxel
    fun outboxCleanupWorker(): ApplicationWorker = fixedDelayWorker("preference-outbox-cleanup", 1.hours) {
        runCatchingCancellable { repository.deletePublishedBefore(Instant.now().minus(PUBLISHED_RETENTION)) }
            .onFailure { logger().warn("Failed to clean up published outbox records", it) }
    }

    private suspend fun drainAvailableRecords() {
        repeat(MAX_RECORDS_PER_DRAIN) {
            currentCoroutineContext().ensureActive()
            when (repository.dispatchNextIfLeader(::publish)) {
                PreferenceOutboxDispatchResult.PUBLISHED -> Unit

                PreferenceOutboxDispatchResult.EMPTY,
                PreferenceOutboxDispatchResult.BUSY,
                -> return
            }
        }
    }

    private suspend fun publish(event: PreferenceEvent) {
        kafkaPublisher.send(
            ProducerRecord(
                event.topic,
                event.partition,
                event.key.encodeToByteArray(),
                event.payload.toString().encodeToByteArray(),
            ),
        )
    }

    private companion object {
        const val MAX_RECORDS_PER_DRAIN = 500
        val PUBLISHED_RETENTION: Duration = Duration.ofDays(7)
    }
}
