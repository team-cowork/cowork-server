package com.cowork.team.global.projection

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.jdbc.core.JdbcTemplate

class ProjectionCheckpointStoreTest :
    DescribeSpec({
        val stream = ProjectionStream("team-group", "team-topic", "cowork-preference")
        val topicId = "topic-id"

        lateinit var jdbcTemplate: JdbcTemplate
        lateinit var store: ProjectionCheckpointStore
        val sql = slot<String>()
        val args = mutableListOf<Array<Any?>>()

        beforeEach {
            args.clear()
            jdbcTemplate = mockk()
            every { jdbcTemplate.update(capture(sql), *anyVararg()) } answers {
                @Suppress("UNCHECKED_CAST")
                args += (invocation.args[1] as Array<Any?>)
                1
            }
            store = ProjectionCheckpointStore(jdbcTemplate, mockk())
        }

        describe("ProjectionCheckpointStore 클래스의 advance 메서드는") {
            it("현재 topic generation의 checkpoint만 전진시킨다") {
                store.advance(stream, 0, 8L, topicId)

                sql.captured shouldContain "AND BINARY topic_id = BINARY ?"
                args.last().toList() shouldContainExactly listOf(8L, stream.consumerGroup, stream.topic, 0, topicId)
            }
        }

        describe("ProjectionCheckpointStore 클래스의 quarantineAndLatch 메서드는") {
            it("가장 큰 invalid offset을 유지하고 새 gap이면 recovery snapshot을 초기화한다") {
                store.quarantineAndLatch(stream, ConsumerRecord(stream.topic, 0, 9L, "key", "bad"), "invalid", topicId)

                sql.captured shouldContain "GREATEST("
                sql.captured shouldContain "recovery_snapshot_id = IF("
                sql.captured shouldNotContain "invalid_record_offset > ?"
                args.last().toList() shouldContainExactly
                    listOf(9L, 9L, stream.consumerGroup, stream.topic, 0, topicId)
            }
        }
    })
