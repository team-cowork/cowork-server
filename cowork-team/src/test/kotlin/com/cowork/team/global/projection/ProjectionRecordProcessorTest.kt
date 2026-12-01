package com.cowork.team.global.projection

import io.kotest.core.spec.style.DescribeSpec
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.apache.kafka.clients.consumer.ConsumerRecord
import tools.jackson.module.kotlin.jacksonObjectMapper

class ProjectionRecordProcessorTest :
    DescribeSpec({
        val stream = ProjectionStream("team-group", "team-topic", "cowork-preference")
        val topicId = "topic-id"

        lateinit var projectionCheckpointStore: ProjectionCheckpointStore
        lateinit var projectionReadinessState: ProjectionReadinessState
        lateinit var processor: ProjectionRecordProcessor

        beforeEach {
            projectionCheckpointStore = mockk(relaxed = true)
            projectionReadinessState = mockk(relaxed = true)
            val projectionTopicGenerationRegistry = mockk<ProjectionTopicGenerationRegistry>()
            every { projectionTopicGenerationRegistry.topicId(stream) } returns topicId
            processor = ProjectionRecordProcessor(
                projectionCheckpointStore,
                jacksonObjectMapper(),
                projectionTopicGenerationRegistry,
                projectionReadinessState,
            )
        }

        fun marker(snapshotId: String) = ConsumerRecord(
            stream.topic,
            0,
            7L,
            ProjectionSnapshotCompletion.key(0),
            """
            {"eventType":"${ProjectionSnapshotCompletion.EVENT_TYPE}","topic":"${stream.topic}","partition":0,
             "snapshotId":"$snapshotId","occurredAt":"2026-01-01T00:00:00Z","source":"cowork-preference"}
            """.trimIndent(),
        )

        describe("ProjectionRecordProcessor 클래스의 processControlRecord 메서드는") {
            context("대문자 snapshotId completion marker인 경우") {
                it("정규화한 UUID로 기록하고 topicId로 fence해 offset을 전진시킨다") {
                    processor.processControlRecord(stream, marker("7C9E6679-7425-40DE-944B-E07FC1F90AE7"))

                    verify {
                        projectionCheckpointStore.markSnapshotCompleted(
                            stream,
                            0,
                            7L,
                            topicId,
                            "7c9e6679-7425-40de-944b-e07fc1f90ae7",
                        )
                        projectionCheckpointStore.advance(stream, 0, 8L, topicId)
                    }
                }
            }
        }

        describe("ProjectionRecordProcessor 클래스의 applyRecord 메서드는") {
            it("현재 topicId로 fence해 offset을 전진시킨다") {
                processor.applyRecord(stream, ConsumerRecord(stream.topic, 1, 3L, "key", "value")) {}

                verify { projectionCheckpointStore.advance(stream, 1, 4L, topicId) }
            }
        }

        describe("ProjectionRecordProcessor 클래스의 quarantineRecord 메서드는") {
            it("latch를 설정하고 현재 topicId로 fence해 offset을 전진시킨다") {
                val record = ConsumerRecord(stream.topic, 2, 5L, "key", "bad")

                processor.quarantineRecord(stream, record, "invalid")

                verify {
                    projectionReadinessState.markNotReady(stream)
                    projectionCheckpointStore.quarantineAndLatch(stream, record, "invalid", topicId)
                    projectionCheckpointStore.advance(stream, 2, 6L, topicId)
                }
            }
        }
    })
