package com.cowork.preference.global.projection.consumer

import com.cowork.preference.global.config.kafkaClientProperties
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.projection.broker.ProjectionTopicIdentityProvider
import com.cowork.preference.global.projection.broker.ProjectionTopicState
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpointRepository
import com.cowork.preference.global.projection.checkpoint.ProjectionPartitionRange
import com.cowork.preference.global.projection.checkpoint.QuarantinedProjectionRecord
import com.cowork.preference.global.projection.readiness.ProjectionReadiness
import com.cowork.preference.global.projection.snapshot.ProjectionSnapshotCompletion
import io.vertx.core.Future
import io.vertx.core.Promise
import io.vertx.core.Vertx
import io.vertx.kafka.client.common.TopicPartition
import io.vertx.kafka.client.consumer.KafkaConsumer
import io.vertx.kafka.client.consumer.KafkaConsumerRecord
import io.vertx.kafka.client.consumer.KafkaConsumerRecords
import io.vertx.kafka.client.consumer.OffsetAndMetadata
import io.vertx.kotlin.coroutines.coAwait
import io.vertx.kotlin.coroutines.dispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class ProjectionStateConsumer(
    private val vertx: Vertx,
    bootstrapServers: String,
    private val groupId: String,
    private val topic: String,
    private val expectedSnapshotSource: String,
    private val handler: ProjectionRecordHandler,
    private val checkpointRepository: ProjectionCheckpointRepository,
    private val topicIdentity: ProjectionTopicIdentityProvider,
    private val readiness: ProjectionReadiness,
    scope: CoroutineScope,
) {
    private val consumerJob = Job(scope.coroutineContext[Job])
    private val consumerScope = CoroutineScope(scope.coroutineContext + consumerJob + vertx.dispatcher())
    private val closePromise = Promise.promise<Void>()
    private val assignmentBlocked = AtomicBoolean(true)
    private val applyBlocked = AtomicBoolean(false)
    private val checkpointRangeBlocked = AtomicBoolean(false)
    private var assignment: Assignment? = null

    @Volatile
    private var assignedTopicId: String? = null

    @Volatile
    private var closed = false
    private val consumer = KafkaConsumer.create<String, String>(
        vertx,
        kafkaClientProperties() + mapOf(
            "bootstrap.servers" to bootstrapServers,
            "key.deserializer" to "org.apache.kafka.common.serialization.StringDeserializer",
            "value.deserializer" to "org.apache.kafka.common.serialization.StringDeserializer",
            "group.id" to groupId,
            "auto.offset.reset" to "earliest",
            "enable.auto.commit" to "false",
            "isolation.level" to "read_committed",
        ),
    )

    init {
        consumerJob.invokeOnCompletion { error ->
            readiness.markUnavailable("$topic consumer stopped")
            consumer.close().onComplete { result ->
                when {
                    error != null && error !is CancellationException -> closePromise.fail(error)
                    result.failed() -> closePromise.fail(result.cause())
                    else -> closePromise.complete()
                }
            }
        }
    }

    fun start() {
        consumer.exceptionHandler { error ->
            if (closed || !consumerJob.isActive) return@exceptionHandler
            readiness.markUnavailable("$topic consumer failure")
            logger().error("Kafka projection consumer failed topic={}", topic, error)
        }
        consumer.partitionsRevokedHandler { partitions ->
            if (closed || !consumerJob.isActive) return@partitionsRevokedHandler
            assignment?.scope?.coroutineContext?.get(Job)?.cancel()
            assignmentBlocked.set(true)
            assignedTopicId = null
            readiness.markInitializing("Kafka partition rebalance in progress")
            // Keep polling for reassignment while record application remains blocked.
            consumer.resume()
            logger().info("Kafka projection partitions revoked topic={} partitions={}", topic, partitions)
        }
        consumer.partitionsAssignedHandler(::initializeAssignedPartitions)
        consumer.batchHandler { records ->
            // Initialization seeks back to the database checkpoint, so pre-seek batches must be discarded.
            if (closed || assignmentBlocked.get() || checkpointRangeBlocked.get()) return@batchHandler
            val currentAssignment = assignment?.takeIf { it.scope.isActive } ?: return@batchHandler
            if (!currentAssignment.acceptingBatches) {
                // Leave checkpoints unchanged and recover these prefetched records by seeking before resume.
                currentAssignment.replayRequired = true
                return@batchHandler
            }
            currentAssignment.acceptingBatches = false
            currentAssignment.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                retry("pause assigned Kafka partitions while applying records") {
                    awaitConsumerOperation { consumer.pause(currentAssignment.partitions) }
                }
                if (checkpointRangeBlocked.get()) return@launch
                processBatchWithRetry(records, currentAssignment)
                if (checkpointRangeBlocked.get()) return@launch
                resumeAssignment(currentAssignment)
            }
        }

        consumerScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                subscribeWithRetry()
                awaitCancellation()
            } finally {
                readiness.markUnavailable("$topic consumer stopped")
            }
        }
    }

    fun close(): Future<Void> {
        closed = true
        assignmentBlocked.set(true)
        readiness.markUnavailable("$topic consumer stopped")
        consumerJob.cancel()
        return closePromise.future()
    }

    private suspend fun subscribeWithRetry() {
        retry("subscribe $topic consumer") {
            awaitConsumerOperation { consumer.subscribe(topic) }
        }
        logger().info("Kafka projection consumer subscribed topic={} group={}", topic, groupId)
    }

    private fun initializeAssignedPartitions(partitions: Set<TopicPartition>) {
        if (closed || !consumerJob.isActive) return
        val previousJob = assignment?.scope?.coroutineContext?.get(Job)
        previousJob?.cancel()
        val currentAssignment = Assignment(
            partitions.toSet(),
            CoroutineScope(consumerScope.coroutineContext + Job(consumerJob)),
        )
        assignment = currentAssignment
        assignmentBlocked.set(true)
        applyBlocked.set(false)
        assignedTopicId = null
        readiness.markInitializing("initializing Kafka partition checkpoints")
        consumer.resume()
        currentAssignment.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Enter the drain before dispatch so successive reassignments cannot skip an older worker's cleanup.
            withContext(NonCancellable) { previousJob?.join() }
            currentCoroutineContext().ensureActive()
            val localRangeViolation = initializeAssignedPartitionsWithRetry(currentAssignment)
            checkpointRangeBlocked.set(localRangeViolation)
            currentAssignment.scope.launch { publishAppliedOffsets(currentAssignment) }
            assignmentBlocked.set(false)
            readiness.markInitialized()
            refreshReadiness()
            resumeAssignment(currentAssignment)
            while (true) {
                delay(READINESS_REFRESH_INTERVAL)
                refreshReadiness()
            }
        }
    }

    private suspend fun initializeAssignedPartitionsWithRetry(currentAssignment: Assignment): Boolean =
        retry("initialize assigned partition checkpoints") {
            val partitions = currentAssignment.partitions
            awaitConsumerOperation { consumer.pause(partitions) }
            val topicState = topicIdentity.topicState(topic)
            currentCoroutineContext().ensureActive()
            val result = checkpointRepository.initializeAssignment(
                consumerGroup = groupId,
                topic = topic,
                topicId = topicState.topicId,
                ranges = topicState.ranges.map { (partition, range) ->
                    ProjectionPartitionRange(partition, range.beginningOffset, range.endOffset)
                },
                assignedPartitions = partitions.mapTo(mutableSetOf()) { it.partition },
            )
            currentCoroutineContext().ensureActive()
            partitions.sortedBy(TopicPartition::getPartition).forEach { partition ->
                val decision = result.assigned.getValue(partition.partition)
                val seekOffset = decision.seekOffset
                awaitConsumerOperation { consumer.seek(partition, seekOffset) }
                logger().info(
                    "Kafka projection partition initialized topic={} partition={} checkpoint={} topicId={}",
                    topic,
                    partition.partition,
                    seekOffset,
                    topicState.topicId,
                )
            }
            for (partition in partitions) {
                val decision = result.assigned.getValue(partition.partition)
                if (decision.invalidCheckpointOffset == null) {
                    currentAssignment.pendingOffsets[partition] = decision.seekOffset
                }
            }
            assignedTopicId = topicState.topicId
            result.invalidCheckpoint
        }

    private suspend fun publishAppliedOffsets(currentAssignment: Assignment) {
        while (true) {
            retry("commit applied projection offsets") {
                val pending = currentAssignment.pendingOffsets.toMap()
                if (pending.isEmpty()) return@retry
                val offsets = pending.mapValues { (_, nextOffset) -> OffsetAndMetadata(nextOffset, "") }
                awaitConsumerOperation { consumer.commit(offsets) }
                pending.forEach { (partition, offset) -> currentAssignment.pendingOffsets.remove(partition, offset) }
            }
            delay(OFFSET_COMMIT_INTERVAL)
        }
    }

    private suspend fun processBatchWithRetry(
        records: KafkaConsumerRecords<String, String>,
        currentAssignment: Assignment,
    ) {
        val rangeIsValid = retry("validate batch checkpoint range") {
            validateBatchCheckpointRange(records)
        }
        if (!rangeIsValid) return
        for (index in 0 until records.size()) {
            if (checkpointRangeBlocked.get()) return
            processWithRetry(records.recordAt(index), currentAssignment)
        }
    }

    private suspend fun validateBatchCheckpointRange(records: KafkaConsumerRecords<String, String>): Boolean {
        if (records.isEmpty) return true
        val checkpoints = checkpointRepository.load(groupId, topic)
        currentCoroutineContext().ensureActive()
        val topicState = topicIdentity.topicState(topic)
        currentCoroutineContext().ensureActive()
        val rangeViolation = hasRangeViolation(checkpoints, topicState)
        if (rangeViolation) {
            checkpointRangeBlocked.set(true)
            readiness.markUnavailable("database checkpoint is outside the retained Kafka range")
            pauseAssignedPartitions()
        }
        return !rangeViolation
    }

    private suspend fun processWithRetry(record: KafkaConsumerRecord<String, String>, currentAssignment: Assignment) {
        val partition = TopicPartition(record.topic(), record.partition())
        while (true) {
            currentCoroutineContext().ensureActive()
            if (checkpointRangeBlocked.get()) return
            val checkpoint = checkpoint(record.partition(), record.offset() + 1)
            try {
                processRecord(checkpoint, record)
                currentCoroutineContext().ensureActive()
                currentAssignment.pendingOffsets[partition] = checkpoint.nextOffset
                if (checkpointRangeBlocked.get()) return
                retry("align consumer position with database checkpoint") {
                    if (checkpointRangeBlocked.get()) return@retry
                    awaitConsumerOperation { consumer.seek(partition, checkpoint.nextOffset) }
                    Unit
                }
                applyBlocked.set(false)
                return
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                if (checkpointRangeBlocked.get()) return
                applyBlocked.set(true)
                readiness.markUnavailable("$topic projection apply failed")
                logger().error(
                    "Failed to apply Kafka projection record; retrying topic={} partition={} offset={}",
                    record.topic(),
                    record.partition(),
                    record.offset(),
                    error,
                )
                retry("rewind consumer position after failed projection apply") {
                    if (checkpointRangeBlocked.get()) return@retry
                    awaitConsumerOperation { consumer.seek(partition, record.offset()) }
                    Unit
                }
                if (checkpointRangeBlocked.get()) return
                delay(RETRY_DELAY)
            }
        }
    }

    private suspend fun processRecord(checkpoint: ProjectionCheckpoint, record: KafkaConsumerRecord<String, String>) {
        if (ProjectionSnapshotCompletion.isReserved(record.key())) {
            val violation = ProjectionSnapshotCompletion.violation(
                record.key(),
                record.value(),
                record.topic(),
                record.partition(),
                expectedSnapshotSource,
            )
            if (violation == null) {
                checkpointRepository.completeSnapshot(checkpoint, record.offset())
            } else {
                quarantine(checkpoint, record, violation)
            }
            return
        }
        handler.apply(checkpoint, record.key(), record.value())?.let { reason ->
            quarantine(checkpoint, record, reason)
        }
    }

    private suspend fun quarantine(
        checkpoint: ProjectionCheckpoint,
        record: KafkaConsumerRecord<String, String>,
        reason: String,
    ) {
        currentCoroutineContext().ensureActive()
        checkpointRepository.quarantineAndAdvance(
            checkpoint,
            QuarantinedProjectionRecord(record.key(), record.value(), reason),
        )
        currentCoroutineContext().ensureActive()
        checkpointRangeBlocked.set(true)
        readiness.markUnavailable("$topic invalid projection record requires manual rebuild")
        pauseAssignedPartitions()
        logger().error(
            "Quarantined invalid projection record topic={} partition={} offset={} reason={}",
            record.topic(),
            record.partition(),
            record.offset(),
            reason,
        )
    }

    private suspend fun refreshReadiness() {
        currentCoroutineContext().ensureActive()
        if (assignmentBlocked.get()) return
        runCatching {
            val checkpoints = checkpointRepository.load(groupId, topic)
            currentCoroutineContext().ensureActive()
            val barriers = checkpointRepository.loadBarriers(groupId, topic)
            currentCoroutineContext().ensureActive()
            val topicState = topicIdentity.topicState(topic)
            currentCoroutineContext().ensureActive()
            if (hasRangeViolation(checkpoints, topicState)) {
                checkpointRangeBlocked.set(true)
                pauseAssignedPartitions()
            }
            if (assignmentBlocked.get() || applyBlocked.get() || checkpointRangeBlocked.get()) {
                readiness.markUnavailable("$topic consumer is not ready to apply records")
            } else {
                readiness.evaluate(barriers, checkpoints, topicState)
            }
        }.onFailure { error ->
            if (error is CancellationException) throw error
            currentCoroutineContext().ensureActive()
            readiness.markUnavailable("projection readiness verification failed")
            logger().warn("Unable to verify Kafka projection readiness topic={}", topic, error)
        }
    }

    private suspend fun pauseAssignedPartitions() {
        val assignments = awaitConsumerOperation { consumer.assignment() }
        if (assignments.isNotEmpty()) awaitConsumerOperation { consumer.pause(assignments) }
    }

    private suspend fun restoreCheckpointPositions(currentAssignment: Assignment) {
        retry("restore prefetched Kafka records from database checkpoints") {
            val checkpoints = checkpointRepository.load(groupId, topic)
            currentCoroutineContext().ensureActive()
            val topicState = topicIdentity.topicState(topic)
            currentCoroutineContext().ensureActive()
            if (checkpointRangeBlocked.get()) return@retry
            if (topicState.topicId != assignedTopicId || hasRangeViolation(checkpoints, topicState)) {
                checkpointRangeBlocked.set(true)
                readiness.markUnavailable("database checkpoint is outside the retained Kafka range")
                return@retry
            }
            for (partition in currentAssignment.partitions.sortedBy(TopicPartition::getPartition)) {
                if (checkpointRangeBlocked.get()) return@retry
                val checkpoint = requireNotNull(checkpoints[partition.partition])
                awaitConsumerOperation { consumer.seek(partition, checkpoint.nextOffset) }
            }
            currentAssignment.replayRequired = false
        }
    }

    private suspend fun resumeAssignment(currentAssignment: Assignment) {
        var pauseBeforeResume = false
        retry("resume assigned Kafka projection partitions") {
            if (pauseBeforeResume) {
                awaitConsumerOperation { consumer.pause(currentAssignment.partitions) }
            }
            if (checkpointRangeBlocked.get()) return@retry
            if (currentAssignment.replayRequired) restoreCheckpointPositions(currentAssignment)
            if (checkpointRangeBlocked.get()) return@retry
            pauseBeforeResume = true
            awaitConsumerOperation {
                consumer.resume(currentAssignment.partitions).onSuccess {
                    // Native resume completion runs before the same worker's next poll delivers a batch.
                    if (
                        assignment === currentAssignment &&
                        currentAssignment.scope.isActive &&
                        !checkpointRangeBlocked.get()
                    ) {
                        currentAssignment.acceptingBatches = true
                    }
                }
            }
        }
    }

    private fun hasRangeViolation(
        checkpoints: Map<Int, ProjectionCheckpoint>,
        topicState: ProjectionTopicState,
    ): Boolean = checkpoints.keys != topicState.ranges.keys || topicState.ranges.any { (partition, range) ->
        checkpoints[partition]?.let { checkpoint ->
            checkpoint.topicId != topicState.topicId ||
                checkpoint.invalidCheckpointOffset != null ||
                checkpoint.invalidRecordOffset != null ||
                checkpoint.nextOffset !in range.beginningOffset..range.endOffset
        } ?: true
    }

    private fun checkpoint(partition: Int, nextOffset: Long): ProjectionCheckpoint = ProjectionCheckpoint(
        consumerGroup = groupId,
        topic = topic,
        partition = partition,
        nextOffset = nextOffset,
        topicId = requireNotNull(assignedTopicId) { "Kafka topic generation is not assigned" },
    )

    private suspend fun <T> retry(operation: String, block: suspend () -> T): T {
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                val result = block()
                currentCoroutineContext().ensureActive()
                return result
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                logger().error("Failed to {}; retrying", operation, error)
                delay(RETRY_DELAY)
            }
        }
    }

    private suspend fun <T> awaitConsumerOperation(operation: () -> Future<T>): T {
        currentCoroutineContext().ensureActive()
        // Kafka commands already queued on its worker must settle before assignment replacement or close.
        val result = withContext(NonCancellable) { operation().coAwait() }
        currentCoroutineContext().ensureActive()
        return result
    }

    private companion object {
        val RETRY_DELAY: Duration = 1.seconds
        val OFFSET_COMMIT_INTERVAL: Duration = 1.seconds
        val READINESS_REFRESH_INTERVAL: Duration = 1.seconds
    }

    private class Assignment(val partitions: Set<TopicPartition>, val scope: CoroutineScope) {
        val pendingOffsets = mutableMapOf<TopicPartition, Long>()
        var acceptingBatches = false
        var replayRequired = false
    }
}
