package com.cowork.applet.global.projection

import java.util.{LinkedHashMap as JavaLinkedHashMap, List as JavaList, Map as JavaMap}
import org.apache.kafka.clients.consumer.{ConsumerRecord, ConsumerRecords}
import org.apache.kafka.common.TopicPartition

class KafkaProjectionStreamTest extends munit.FunSuite:

  private val first = TopicPartition("topic", 0)
  private val second = TopicPartition("topic", 1)
  private val third = TopicPartition("topic", 2)

  private def record(partition: TopicPartition, offset: Long) =
    ConsumerRecord[String, String](partition.topic(), partition.partition(), offset, "key", "value")

  // Map.of는 순회 순서가 정해지지 않으므로 partition 처리 순서를 LinkedHashMap으로 고정한다.
  private val batch = JavaLinkedHashMap[TopicPartition, JavaList[ConsumerRecord[String, String]]]()
  batch.put(first, JavaList.of(record(first, 10), record(first, 11)))
  batch.put(second, JavaList.of(record(second, 20), record(second, 21)))
  batch.put(third, JavaList.of(record(third, 30)))

  private val records = ConsumerRecords[String, String](batch, JavaMap.of())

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
