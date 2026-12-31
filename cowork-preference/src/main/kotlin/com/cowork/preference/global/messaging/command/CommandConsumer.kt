package com.cowork.preference.global.messaging.command

import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.messaging.command.model.CommandDecision
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.vaxcer.data.kafka.KafkaSubscription

abstract class CommandConsumer<C, E>(
    override val group: String,
    override val topic: String,
    private val label: String,
) : KafkaSubscription {
    protected abstract fun parse(key: String?, value: String?): CommandDecision<C, E>

    protected abstract suspend fun applyCommand(command: C)

    protected abstract suspend fun rejectInvalid(envelope: E, record: CommandQuarantineRecord, reason: String)

    protected abstract suspend fun quarantine(record: CommandQuarantineRecord)

    override suspend fun handle(record: ConsumerRecord<ByteArray, ByteArray>) {
        val key = record.key()?.decodeToString()
        val payload = record.value()?.decodeToString()
        fun invalid(reason: String) = CommandQuarantineRecord(
            record.topic(),
            record.partition(),
            record.offset(),
            key,
            payload,
            reason,
        )

        when (val decision = parse(key, payload)) {
            is CommandDecision.Apply -> applyCommand(decision.command)

            is CommandDecision.Reject -> {
                rejectInvalid(decision.envelope, invalid(decision.reason), decision.reason)
                logger().error(
                    "Reject invalid {} at {}-{}@{}: {}",
                    label,
                    topic,
                    record.partition(),
                    record.offset(),
                    decision.reason,
                )
            }

            is CommandDecision.Quarantine -> {
                quarantine(invalid(decision.reason))
                logger().error(
                    "Quarantine invalid {} at {}-{}@{}: {}",
                    label,
                    topic,
                    record.partition(),
                    record.offset(),
                    decision.reason,
                )
            }
        }
    }
}
