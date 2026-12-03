package com.cowork.preference.global.messaging.command

import com.cowork.preference.global.config.kafkaClientProperties
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.messaging.command.model.CommandDecision
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import io.vertx.core.Future
import io.vertx.core.Vertx
import io.vertx.kafka.client.common.TopicPartition
import io.vertx.kafka.client.consumer.KafkaConsumer
import io.vertx.kafka.client.consumer.KafkaConsumerRecord
import io.vertx.kafka.client.consumer.OffsetAndMetadata
import io.vertx.kotlin.coroutines.coAwait
import io.vertx.kotlin.coroutines.dispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * Applies one command topic record by record and commits each batch only after every record is applied,
 * rejected, or quarantined. Subclasses stay in their domain package so the logger keeps the domain module.
 */
abstract class CommandConsumer<C, E>(
    private val vertx: Vertx,
    bootstrapServers: String,
    private val groupId: String,
    private val topic: String,
    /** Consumer name in consumer event logs, such as "channel role policy command". */
    private val label: String,
    /** Command name in rejection and quarantine logs, such as "channel role policy command". */
    private val recordLabel: String,
    private val scope: CoroutineScope,
) {
    private class PendingPartition {
        val records = ArrayDeque<KafkaConsumerRecord<String, String>>()
        var completedOffset: OffsetAndMetadata? = null
        var worker: Job? = null
    }

    private val pending = mutableMapOf<TopicPartition, PendingPartition>()
    private var polling: Job? = null
    private var closed = false
    private val consumer = KafkaConsumer.create<String, String>(
        vertx,
        kafkaClientProperties() + mapOf(
            "bootstrap.servers" to bootstrapServers,
            "key.deserializer" to "org.apache.kafka.common.serialization.StringDeserializer",
            "value.deserializer" to "org.apache.kafka.common.serialization.StringDeserializer",
            "group.id" to groupId,
            "auto.offset.reset" to "earliest",
            "enable.auto.commit" to "false",
            "isolation.level" to "read_committed",
        ),
    )

    protected abstract fun parse(key: String?, value: String?): CommandDecision<C, E>

    protected abstract suspend fun applyCommand(command: C)

    protected abstract suspend fun rejectInvalid(envelope: E, record: CommandQuarantineRecord, reason: String)

    protected abstract suspend fun quarantine(record: CommandQuarantineRecord)

    fun start() {
        val log = logger()
        consumer.exceptionHandler { log.error("Failed $label consumer", it) }
        consumer.partitionsRevokedHandler { revoked ->
            revoked.forEach { pending.remove(it)?.worker?.cancel() }
        }
        polling = scope.launch(vertx.dispatcher()) {
            retry("subscribe") { consumer.subscribe(topic).coAwait() }
            log.info("Subscribed $label consumer topic={} group={}", topic, groupId)
            while (!closed) {
                val records = retry("poll") { consumer.poll(POLL_TIMEOUT).coAwait() }
                val batches = (0 until records.size()).map(records::recordAt)
                    .groupBy { TopicPartition(it.topic(), it.partition()) }
                if (batches.isNotEmpty()) {
                    retry("pause fetched partitions") { consumer.pause(batches.keys).coAwait() }
                    for ((partition, batch) in batches) {
                        val partitionWork = pending.getOrPut(partition, ::PendingPartition)
                        partitionWork.completedOffset = null
                        partitionWork.records.addAll(batch)
                        if (partitionWork.worker?.isActive != true) {
                            partitionWork.worker = launch { process(partitionWork) }
                        }
                    }
                }
                commitCompletedPartitions()
            }
        }
    }

    fun close(): Future<Void> {
        closed = true
        polling?.cancel()
        return consumer.close()
    }

    private suspend fun commitCompletedPartitions() {
        val offsets = pending.mapNotNull { (partition, work) ->
            work.completedOffset?.let { partition to it }
        }.toMap()
        if (offsets.isEmpty()) return
        try {
            consumer.commit(offsets).coAwait()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // Poll before retrying so a rebalance can revoke work from the previous assignment.
            logger().warn("Retry {} command offset commit after polling", topic, error)
            return
        }
        retry("resume committed partitions") { consumer.resume(offsets.keys).coAwait() }
        pending.keys.removeAll(offsets.keys)
    }

    private suspend fun process(partition: PendingPartition) {
        while (partition.records.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val record = partition.records.removeFirst()
            when (val decision = parse(record.key(), record.value())) {
                is CommandDecision.Apply -> retry("apply", record) { applyCommand(decision.command) }

                is CommandDecision.Reject -> {
                    retry("rejection", record) {
                        rejectInvalid(decision.envelope, quarantineRecord(record, decision.reason), decision.reason)
                    }
                    logInvalid("Rejected", record, decision.reason)
                }

                is CommandDecision.Quarantine -> {
                    retry("quarantine", record) { quarantine(quarantineRecord(record, decision.reason)) }
                    logInvalid("Quarantined", record, decision.reason)
                }
            }
            if (partition.records.isEmpty()) {
                partition.completedOffset = OffsetAndMetadata(record.offset() + 1, "")
            }
        }
    }

    private fun logInvalid(action: String, record: KafkaConsumerRecord<String, String>, reason: String) {
        logger().error(
            "$action invalid $recordLabel topic={} partition={} offset={} reason={}",
            record.topic(),
            record.partition(),
            record.offset(),
            reason,
        )
    }

    private fun quarantineRecord(
        record: KafkaConsumerRecord<String, String>,
        reason: String,
    ): CommandQuarantineRecord = CommandQuarantineRecord(
        topic = record.topic(),
        partition = record.partition(),
        offset = record.offset(),
        key = record.key(),
        payload = record.value(),
        reason = reason,
    )

    private suspend fun <T> retry(
        operation: String,
        record: KafkaConsumerRecord<String, String>? = null,
        block: suspend () -> T,
    ): T {
        while (!closed) {
            currentCoroutineContext().ensureActive()
            try {
                return block()
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (record == null) {
                    logger().error("Failed $label consumer {}; retrying", operation, error)
                } else {
                    logger().error(
                        "Failed $label $operation; retrying topic={} partition={} offset={}",
                        record.topic(),
                        record.partition(),
                        record.offset(),
                        error,
                    )
                }
                delay(RETRY_DELAY)
            }
        }
        throw CancellationException("Stopped $label operation for this assignment")
    }

    private companion object {
        val POLL_TIMEOUT = 100.milliseconds.toJavaDuration()
        val RETRY_DELAY: Duration = 1.seconds
    }
}
