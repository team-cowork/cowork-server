package com.cowork.applet.global.projection

import java.util.{List as JavaList, Map as JavaMap}
import org.apache.kafka.clients.consumer.{ConsumerRecord, ConsumerRecords}
import org.apache.kafka.common.TopicPartition

class KafkaProjectionStreamTest extends munit.FunSuite:

  private val first = TopicPartition("topic", 0)
  private val second = TopicPartition("topic", 1)
  private val third = TopicPartition("topic", 2)

  private def record(partition: TopicPartition, offset: Long) =
    ConsumerRecord[String, String](partition.topic(), partition.partition(), offset, "key", "value")

  private val records = ConsumerRecords[String, String](
    JavaMap.of(
      first,
      JavaList.of(record(first, 10), record(first, 11)),
      second,
      JavaList.of(record(second, 20), record(second, 21)),
      third,
      JavaList.of(record(third, 30))
    ),
    JavaMap.of()
  )

  test("applyBatch / 모든 레코드 성공 / 실패를 반환하지 않는다") {
    // When
    val failure = KafkaProjectionStream.applyBatch(records)(_ => ())

    // Then
    assertEquals(failure, None)
  }

  test("applyBatch / 한 파티션 중간에서 실패 / 배치의 모든 파티션을 첫 미처리 offset으로 되돌린다") {
    // When
    val failure = KafkaProjectionStream.applyBatch(records) { r =>
      if r.partition() == second.partition() && r.offset() == 21 then throw IllegalStateException("storage down")
    }

    // Then
    val rewind = failure.map(_.rewind).getOrElse(fail("expected a failure"))
    assertEquals(failure.map(_.record.offset()), Some(21L))
    assertEquals(rewind(second), 21L)
    assertEquals(rewind(third), 30L)
    assertEquals(rewind(first), 12L)
  }
