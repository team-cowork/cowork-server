package com.cowork.applet.global.projection

import java.time.Duration
import java.util.{Collection as JavaCollection, List as JavaList, Properties}
import org.apache.kafka.clients.consumer.{ConsumerRebalanceListener, ConsumerRecord, ConsumerRecords, KafkaConsumer, OffsetAndMetadata}
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.WakeupException
import org.apache.kafka.common.serialization.StringDeserializer
import play.api.Logger
import scala.concurrent.Await
import scala.concurrent.duration.DurationInt
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

// Restore from the durable checkpoint and publish applied positions to the broker after storage succeeds.
final class KafkaProjectionStream(
    clientProperties: Properties,
    projectionStore: ProjectionStore,
    val readiness: ProjectionReadiness,
    handler: ProjectionRecordHandler
):
  private val logger = Logger(getClass)
  @volatile private var running = true

  private val consumer =
    val properties = Properties()
    properties.putAll(clientProperties)
    properties.put("group.id", handler.group)
    properties.put("enable.auto.commit", "false")
    properties.put("auto.offset.reset", "earliest")
    properties.put("max.poll.records", "100")
    properties.put("key.deserializer", classOf[StringDeserializer].getName)
    properties.put("value.deserializer", classOf[StringDeserializer].getName)
    KafkaConsumer[String, String](properties)

  private val thread = Thread(() => run(), s"projection-${handler.topic}")
  thread.setDaemon(true)

  def start(): Unit = thread.start()

  def stop(): Unit =
    running = false
    consumer.wakeup()
    thread.join(10_000)

  private def run(): Unit =
    val pending = mutable.Map.empty[TopicPartition, OffsetAndMetadata]
    try
      consumer.subscribe(
        JavaList.of(handler.topic),
        new ConsumerRebalanceListener:
          override def onPartitionsAssigned(partitions: JavaCollection[TopicPartition]): Unit =
            pending --= partitions.asScala
            readiness.onAssigned(consumer, partitions.asScala)
          override def onPartitionsRevoked(partitions: JavaCollection[TopicPartition]): Unit =
            pending --= partitions.asScala
            readiness.onRevoked()
      )
      while running do
        KafkaProjectionStream.applyBatch(consumer.poll(Duration.ofSeconds(1))) { record =>
          process(record)
          pending.update(TopicPartition(record.topic(), record.partition()), OffsetAndMetadata(record.offset() + 1))
        }.foreach {
          case BatchFailure(record, error, rewind) =>
            logger.warn(s"Failed to apply ${handler.topic} offset ${record.offset()}. Retrying it.", error)
            rewind.foreach((partition, offset) => consumer.seek(partition, offset))
            Thread.sleep(1000)
        }
        if pending.nonEmpty then
          try
            consumer.commitSync(pending.asJava, Duration.ofSeconds(10))
            pending.clear()
          catch
            case error: WakeupException => throw error
            case NonFatal(error) => logger.warn(s"Failed to commit applied offsets for ${handler.topic}. Retrying after poll.", error)
    catch
      case _: WakeupException if !running => ()
      case NonFatal(error)                => logger.error(s"Stopped the ${handler.topic} projection stream.", error)
    finally consumer.close(Duration.ofSeconds(5))

  private def process(record: ConsumerRecord[String, String]): Unit =
    val topicId = readiness.topicId
    val partition = record.partition()
    val previous = Await
      .result(projectionStore.checkpoints(handler.group, handler.topic), 10.seconds)
      .get(partition)
      .filter(_.topicId == topicId)
      .getOrElse(throw IllegalStateException("Kafka projection checkpoint generation mismatch"))
    val next = record.offset() + 1
    val (checkpoint, mutation, quarantined) =
      if SnapshotMarker.isReserved(record.key()) then
        SnapshotMarker.parse(record.topic(), partition, record.key(), record.value(), handler.snapshotSource) match
          case Right(snapshotId) =>
            (ProjectionPolicy.markSnapshotCompleted(previous, record.offset(), snapshotId), None, None)
          case Left(reason) => invalid(previous, record, reason)
      else
        handler.mutation(record) match
          case Right(change) => (previous, Some(change), None)
          case Left(reason)  => invalid(previous, record, reason)
    quarantined.foreach(q => logger.error(s"Quarantined ${handler.topic} offset ${q.offset}: ${q.reason}"))
    Await.result(
      projectionStore.commit(
        handler.group,
        handler.topic,
        partition,
        previous,
        ProjectionPolicy.advance(checkpoint, next),
        mutation,
        quarantined
      ),
      30.seconds
    )

  private def invalid(previous: ProjectionCheckpoint, record: ConsumerRecord[String, String], reason: String) =
    (
      ProjectionPolicy.markInvalidRecord(previous, record.offset()),
      None,
      Some(QuarantinedRecord(record.partition(), record.offset(), Option(record.key()), Option(record.value()), reason))
    )

final case class BatchFailure[K, V](record: ConsumerRecord[K, V], error: Throwable, rewind: Map[TopicPartition, Long])

object KafkaProjectionStream:
  // poll moves every partition in the batch past its records, so a failure rewinds each one to its first unprocessed offset.
  private[projection] def applyBatch[K, V](records: ConsumerRecords[K, V])(
      apply: ConsumerRecord[K, V] => Unit
  ): Option[BatchFailure[K, V]] =
    val next = mutable.LinkedHashMap.from(
      records.partitions().asScala.map(partition => partition -> records.records(partition).get(0).offset())
    )
    val iterator = records.iterator().asScala
    var failure = Option.empty[BatchFailure[K, V]]
    while failure.isEmpty && iterator.hasNext do
      val record = iterator.next()
      val partition = TopicPartition(record.topic(), record.partition())
      try
        apply(record)
        next.update(partition, record.offset() + 1)
      catch
        case error: WakeupException => throw error
        case NonFatal(error)        => failure = Some(BatchFailure(record, error, next.toMap))
    failure
