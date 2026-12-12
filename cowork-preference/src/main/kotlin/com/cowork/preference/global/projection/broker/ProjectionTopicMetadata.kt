package com.cowork.preference.global.projection.broker

import io.vaxcer.data.kafka.KafkaTopicInspector
import io.vaxcer.data.kafka.KafkaTopicState
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.kafka.common.IsolationLevel
import kotlin.time.Duration.Companion.seconds

internal suspend fun KafkaTopicInspector.inspectProjectionTopic(topic: String): KafkaTopicState {
    val state = withTimeoutOrNull(10.seconds) { inspect(topic, IsolationLevel.READ_UNCOMMITTED) }
        ?: error("Kafka topic metadata lookup timed out for $topic")
    check(state.partitions.isNotEmpty()) { "Kafka topic has no partitions: $topic" }
    return state
}
