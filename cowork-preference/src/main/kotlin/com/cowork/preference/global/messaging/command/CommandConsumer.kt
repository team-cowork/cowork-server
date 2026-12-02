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
import io.vertx.kafka.client.consumer.KafkaConsumerRecords
import io.vertx.kafka.client.consumer.OffsetAndMetadata
import io.vertx.kotlin.coroutines.coAwait
import io.vertx.kotlin.coroutines.dispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.apache.kafka.clients.consumer.CommitFailedException
import org.apache.kafka.common.errors.RebalanceInProgressException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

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
    private var assignmentEpoch = 0L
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
        consumer.partitionsRevokedHandler { assignmentEpoch++ }
        consumer.partitionsAssignedHandler { assignmentEpoch++ }
        consumer.batchHandler { records ->
            val epoch = assignmentEpoch
            consumer.pause()
            scope.launch(vertx.dispatcher()) {
                try {
                    val offsets = process(records, epoch)
                    if (offsets.isNotEmpty()) {
                        retry("commit applied command offsets", epoch = epoch) {
                            try {
                                consumer.commit(offsets).coAwait()
                            } catch (error: CommitFailedException) {
                                log.warn("Resume polling {} after assignment loss", topic, error)
                            } catch (error: RebalanceInProgressException) {
                                log.warn("Resume polling {} to complete the rebalance", topic, error)
                            }
                        }
                    }
                } finally {
                    if (!closed) consumer.resume()
                }
            }
        }
        scope.launch(vertx.dispatcher()) {
            retry("subscribe") { consumer.subscribe(topic).coAwait() }
            log.info("Subscribed $label consumer topic={} group={}", topic, groupId)
        }
    }

    fun close(): Future<Void> {
        closed = true
        return consumer.close()
    }

    private suspend fun process(
        records: KafkaConsumerRecords<String, String>,
        epoch: Long,
    ): Map<TopicPartition, OffsetAndMetadata> {
        val offsets = mutableMapOf<TopicPartition, OffsetAndMetadata>()
        for (index in 0 until records.size()) {
            if (epoch != assignmentEpoch) break
            val record = records.recordAt(index)
            when (val decision = parse(record.key(), record.value())) {
                is CommandDecision.Apply -> retry("apply", record, epoch) { applyCommand(decision.command) }

                is CommandDecision.Reject -> {
                    retry("rejection", record, epoch) {
                        rejectInvalid(decision.envelope, quarantineRecord(record, decision.reason), decision.reason)
                    }
                    logInvalid("Rejected", record, decision.reason)
                }

                is CommandDecision.Quarantine -> {
                    retry("quarantine", record, epoch) { quarantine(quarantineRecord(record, decision.reason)) }
                    logInvalid("Quarantined", record, decision.reason)
                }
            }
            offsets[TopicPartition(record.topic(), record.partition())] = OffsetAndMetadata(record.offset() + 1, "")
        }
        return offsets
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
        epoch: Long? = null,
        block: suspend () -> T,
    ): T {
        while (!closed && (epoch == null || epoch == assignmentEpoch)) {
            try {
                return block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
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
        val RETRY_DELAY: Duration = 1.seconds
    }
}
