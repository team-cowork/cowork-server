package com.cowork.preference.global.projection.readiness

import com.cowork.preference.global.projection.checkpoint.ProjectionBarrier
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import org.apache.kafka.common.Uuid
import org.vaxcer.data.kafka.KafkaOffsetRange
import org.vaxcer.data.kafka.KafkaTopicState

class ProjectionReadinessEvaluatorTest :
    DescribeSpec({
        describe("시작 시점 이후에 브로커의 끝 오프셋이 증가하면") {
            it("저장된 체크포인트가 새 오프셋에 도달한 뒤 준비 상태를 반환한다") {
                val topicId = Uuid.randomUuid()
                val barriers = mapOf(0 to ProjectionBarrier(topicId.toString(), 4))
                val state = KafkaTopicState(topicId, mapOf(0 to KafkaOffsetRange(0, 7)))
                val checkpoint =
                    ProjectionCheckpoint("group", "topic", 0, 4, topicId.toString(), snapshotCompletedOffset = 3)
                ProjectionReadinessEvaluator.evaluate(barriers, mapOf(0 to checkpoint), state).ready shouldBe false
                ProjectionReadinessEvaluator.evaluate(
                    barriers,
                    mapOf(0 to checkpoint.copy(nextOffset = 7)),
                    state,
                ).ready shouldBe
                    true
            }
        }
    })
