package com.cowork.preference.global.projection.consumer

import com.cowork.preference.global.projection.checkpoint.ProjectionAssignmentResult
import com.cowork.preference.global.projection.checkpoint.ProjectionBarrier
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpointAction
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpointResolution
import com.cowork.preference.global.projection.checkpoint.repository.ProjectionCheckpointRepository
import com.cowork.preference.global.projection.readiness.ProjectionReadiness
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.vaxcer.data.kafka.InvalidKafkaCheckpointException
import io.vaxcer.data.kafka.KafkaOffsetRange
import io.vaxcer.data.kafka.KafkaTopicInspector
import io.vaxcer.data.kafka.KafkaTopicState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.common.IsolationLevel
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.Uuid

class ProjectionStateConsumerTest :
    DescribeSpec({
        val group = "group"
        val topic = "team.member.event"
        val brokerId = Uuid.randomUuid()
        val topicId = brokerId.toString()
        val partitions = listOf(TopicPartition(topic, 0), TopicPartition(topic, 1))
        val ranges = partitions.associate { it.partition() to KafkaOffsetRange(0, 5) }
        val resolution = ProjectionCheckpointResolution(ProjectionCheckpointAction.SEEK, 5, topicId, null)
        val decisions = ranges.mapValues { resolution }
        lateinit var scope: CoroutineScope
        lateinit var repository: ProjectionCheckpointRepository
        lateinit var identity: KafkaTopicInspector
        lateinit var handler: ProjectionRecordHandler
        lateinit var readiness: ProjectionReadiness
        lateinit var consumer: ProjectionStateConsumer
        fun record(partition: Int) =
            ConsumerRecord(topic, partition, 5L, "key".encodeToByteArray(), "payload".encodeToByteArray())

        suspend fun restoreOffsets(): Map<TopicPartition, Long> {
            consumer.onPartitionsAssigned(partitions)
            return consumer.nextOffsets(partitions) { brokerId }
        }

        beforeEach {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            repository = mockk()
            identity = mockk()
            handler = mockk()
            readiness = ProjectionReadiness()
            coEvery { identity.inspect(topic, IsolationLevel.READ_UNCOMMITTED) } returns
                KafkaTopicState(brokerId, ranges)
            coEvery { repository.initializeAssignment(group, topic, topicId, any(), ranges.keys) } returns
                ProjectionAssignmentResult(decisions, false)
            coEvery { repository.load(group, topic) } returns ranges.mapValues { (id, _) ->
                ProjectionCheckpoint(group, topic, id, 5L, topicId, snapshotCompletedOffset = 3)
            }
            coEvery { repository.loadBarriers(group, topic) } returns ranges.mapValues { ProjectionBarrier(topicId, 4) }
            consumer =
                ProjectionStateConsumer(group, topic, "cowork-team", handler, repository, identity, readiness, scope)
        }
        afterEach { scope.cancel() }

        describe("Kafka 파티션을 할당받으면") {
            it("저장된 다음 오프셋을 반환하고 할당 해제 시 준비 상태를 내린다") {
                restoreOffsets() shouldBe partitions.associateWith { 5L }
                consumer.commitOffsetsToKafka shouldBe true
                readiness.isReady shouldBe true
                consumer.onPartitionsRevoked(partitions)
                readiness.isReady shouldBe false
            }

            it("할당받은 토픽과 조회한 토픽의 ID가 다르면 체크포인트를 바꾸지 않는다") {
                consumer.onPartitionsAssigned(partitions)
                shouldThrow<InvalidKafkaCheckpointException> {
                    consumer.nextOffsets(partitions) { Uuid.randomUuid() }
                }
                readiness.isReady shouldBe false
                coVerify(exactly = 0) { repository.initializeAssignment(any(), any(), any(), any(), any()) }
            }

            it("파티션을 할당받지 않은 복제본도 공유 체크포인트의 준비 상태를 확인한다") {
                coEvery { repository.initializeAssignment(group, topic, topicId, any(), emptySet()) } returns
                    ProjectionAssignmentResult(emptyMap(), false)
                consumer.onPartitionsAssigned(emptyList())
                readiness.isReady shouldBe true
            }

            it("해당 구독이 중단되면 재할당이나 다른 구독의 상태로 준비 상태를 복원하지 않는다") {
                restoreOffsets()
                val failure = InvalidKafkaCheckpointException("requires repair")
                consumer.stopped("another-group", topic, failure)
                consumer.stopped(group, "another-topic", failure)
                readiness.isReady shouldBe true

                consumer.stopped(group, topic, failure)
                consumer.onPartitionsRevoked(partitions)
                consumer.onPartitionsAssigned(partitions)
                readiness.isReady shouldBe false
                readiness.snapshot().reason shouldBe
                    "Kafka subscription stopped for $topic (InvalidKafkaCheckpointException)"
            }

            it("복구가 필요한 체크포인트는 구독을 중단하는 오류로 알린다") {
                val invalid = resolution.copy(
                    action = ProjectionCheckpointAction.BLOCK_AFTER_LOG_REWIND,
                    invalidCheckpointOffset = 10L,
                )
                coEvery { repository.initializeAssignment(group, topic, topicId, any(), ranges.keys) } returns
                    ProjectionAssignmentResult(decisions + (0 to invalid), true)
                shouldThrow<InvalidKafkaCheckpointException> { restoreOffsets() }
                readiness.isReady shouldBe false
            }

            it("체크포인트 저장소 조회가 일시적으로 실패하면 재할당에서 복구한다") {
                val storageFailure = IllegalStateException("storage unavailable")
                coEvery { repository.initializeAssignment(group, topic, topicId, any(), ranges.keys) } throws
                    storageFailure
                shouldThrow<IllegalStateException> { restoreOffsets() } shouldBe storageFailure
                readiness.isReady shouldBe false

                coEvery { repository.initializeAssignment(group, topic, topicId, any(), ranges.keys) } returns
                    ProjectionAssignmentResult(decisions, false)
                restoreOffsets() shouldBe partitions.associateWith { 5L }
                readiness.isReady shouldBe true
            }

            it("격리된 레코드가 있으면 저장한 오프셋을 복원하고 처리를 차단한다") {
                coEvery { repository.initializeAssignment(group, topic, topicId, any(), ranges.keys) } returns
                    ProjectionAssignmentResult(decisions, true)
                restoreOffsets() shouldBe partitions.associateWith { 5L }
                shouldThrow<IllegalStateException> { consumer.handle(record(0)) }
                readiness.isReady shouldBe false
                coVerify(exactly = 0) { handler.apply(any(), any(), any()) }
            }

            it("한 파티션의 처리 실패를 다른 파티션의 성공으로 해제하지 않는다") {
                restoreOffsets()
                coEvery { handler.apply(any(), "key", "payload") } throws IllegalStateException("storage unavailable")
                shouldThrow<IllegalStateException> { consumer.handle(record(0)) }
                coEvery { handler.apply(any(), "key", "payload") } returns null
                consumer.handle(record(1))
                consumer.handle(record(1))
                readiness.isReady shouldBe false
                coVerify { handler.apply(ProjectionCheckpoint(group, topic, 1, 6, topicId), "key", "payload") }
            }

            it("보관 범위 밖으로 이동한 체크포인트로는 레코드를 적용하지 않는다") {
                restoreOffsets()
                coEvery { identity.inspect(topic, IsolationLevel.READ_UNCOMMITTED) } returns KafkaTopicState(
                    brokerId,
                    ranges + (0 to KafkaOffsetRange(6, 8)),
                )
                shouldThrow<IllegalStateException> { consumer.handle(record(0)) }
                readiness.isReady shouldBe false
                coVerify(exactly = 0) { handler.apply(any(), any(), any()) }
            }
        }
    })
