package com.cowork.team.global.projection

import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.modulith.NamedInterface
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@Component
@NamedInterface("projection", propagate = false)
class ProjectionRecordProcessor(
    private val projectionCheckpointStore: ProjectionCheckpointStore,
    private val objectMapper: ObjectMapper,
    private val projectionTopicGenerationRegistry: ProjectionTopicGenerationRegistry,
    private val projectionReadinessState: ProjectionReadinessState,
) {

    @Transactional
    fun processControlRecord(stream: ProjectionStream, record: ConsumerRecord<String, String>): Boolean {
        if (!record.key().orEmpty().startsWith(ProjectionSnapshotCompletion.KEY_PREFIX)) return false

        val topicId = requireTopicId(stream)
        val violation = snapshotCompletionViolation(stream, record)
        if (violation != null) {
            quarantineAndLatch(stream, record, violation, topicId)
        } else {
            projectionCheckpointStore.markSnapshotCompleted(
                stream,
                record.partition(),
                record.offset(),
                topicId,
                snapshotId(record),
            )
        }
        projectionCheckpointStore.advance(stream, record.partition(), record.offset() + 1, topicId)
        return true
    }

    @Transactional
    fun applyRecord(stream: ProjectionStream, record: ConsumerRecord<String, String>, applyProjection: () -> Unit) {
        applyProjection()
        projectionCheckpointStore.advance(stream, record.partition(), record.offset() + 1, requireTopicId(stream))
    }

    @Transactional
    fun quarantineRecord(stream: ProjectionStream, record: ConsumerRecord<String, String>, reason: String) {
        val topicId = requireTopicId(stream)
        quarantineAndLatch(stream, record, reason, topicId)
        projectionCheckpointStore.advance(stream, record.partition(), record.offset() + 1, topicId)
    }

    private fun quarantineAndLatch(
        stream: ProjectionStream,
        record: ConsumerRecord<String, String>,
        reason: String,
        topicId: String,
    ) {
        projectionReadinessState.markNotReady(stream)
        projectionCheckpointStore.quarantineAndLatch(stream, record, reason, topicId)
    }

    /** completion marker 계약 검증을 통과한 record에만 사용한다. */
    private fun snapshotId(record: ConsumerRecord<String, String>): String =
        UUID.fromString(objectMapper.readTree(record.value()).path("snapshotId").asString()).toString()

    private fun requireTopicId(stream: ProjectionStream): String =
        checkNotNull(projectionTopicGenerationRegistry.topicId(stream)) {
            "Kafka projection topic generation이 assignment 전에 초기화되지 않았습니다: ${stream.topic}"
        }

    private fun snapshotCompletionViolation(
        stream: ProjectionStream,
        record: ConsumerRecord<String, String>,
    ): String? {
        if (record.key() != ProjectionSnapshotCompletion.key(record.partition())) {
            return "projection snapshot marker key와 partition이 일치하지 않습니다."
        }
        val payload = runCatching { objectMapper.readTree(record.value()) }
            .getOrElse { return "projection snapshot marker JSON 역직렬화 실패: ${it.message}" }
        if (payload.path("eventType").asString() != ProjectionSnapshotCompletion.EVENT_TYPE) {
            return "projection snapshot marker eventType이 유효하지 않습니다."
        }
        if (payload.path("topic").asString() != record.topic()) {
            return "projection snapshot marker topic이 record topic과 일치하지 않습니다."
        }
        if (!payload.path("partition").canConvertToInt() || payload.path("partition").asInt() != record.partition()) {
            return "projection snapshot marker partition이 record partition과 일치하지 않습니다."
        }
        if (runCatching { UUID.fromString(payload.path("snapshotId").asString()) }.isFailure) {
            return "projection snapshot marker snapshotId가 유효하지 않습니다."
        }
        if (runCatching { Instant.parse(payload.path("occurredAt").asString()) }.isFailure) {
            return "projection snapshot marker occurredAt이 유효하지 않습니다."
        }
        val expectedSource = stream.expectedSource
            ?: return "snapshot-backed state stream이 아닌 topic에는 completion marker를 사용할 수 없습니다."
        if (payload.path("source").asString() != expectedSource) {
            return "projection snapshot marker source가 예상 producer와 일치하지 않습니다: $expectedSource"
        }
        return null
    }
}
