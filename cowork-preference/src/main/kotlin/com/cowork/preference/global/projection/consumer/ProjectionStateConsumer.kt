package com.cowork.preference.global.projection.consumer

import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.projection.broker.inspectProjectionTopic
import com.cowork.preference.global.projection.checkpoint.ProjectionAssignmentResult
import com.cowork.preference.global.projection.checkpoint.ProjectionBarrier
import com.cowork.preference.global.projection.checkpoint.ProjectionCheckpoint
import com.cowork.preference.global.projection.checkpoint.ProjectionPartitionRange
import com.cowork.preference.global.projection.checkpoint.QuarantinedProjectionRecord
import com.cowork.preference.global.projection.checkpoint.repository.ProjectionCheckpointRepository
import com.cowork.preference.global.projection.readiness.ProjectionReadiness
import com.cowork.preference.global.projection.snapshot.ProjectionSnapshotCompletion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.Uuid
import org.vaxcer.data.kafka.InvalidKafkaCheckpointException
import org.vaxcer.data.kafka.KafkaCheckpointSubscription
import org.vaxcer.data.kafka.KafkaTopicInspector
import org.vaxcer.data.kafka.KafkaTopicState
import org.vaxcer.messaging.SubscriptionStoppedObserver
import kotlin.time.Duration.Companion.seconds

class ProjectionStateConsumer(
    override val group: String,
    override val topic: String,
    private val expectedSnapshotSource: String,
    private val handler: ProjectionRecordHandler,
    private val checkpointRepository: ProjectionCheckpointRepository,
    private val kafkaTopicInspector: KafkaTopicInspector,
    private val readiness: ProjectionReadiness,
    private val scope: CoroutineScope,
) : KafkaCheckpointSubscription,
    ConsumerRebalanceListener,
    SubscriptionStoppedObserver {
    override val commitOffsetsToKafka = true
    override val rebalanceListener: ConsumerRebalanceListener get() = this

    private data class Progress(
        val checkpoints: MutableMap<Int, ProjectionCheckpoint>,
        val barriers: Map<Int, ProjectionBarrier>,
        val state: KafkaTopicState,
    )

    private class Assignment {
        val brokerTopicId = CompletableDeferred<Uuid?>()
        val initialized = CompletableDeferred<ProjectionAssignmentResult>()
        var topicId: Uuid? = null
        val failedPartitions = mutableSetOf<Int>()
        var invalid = false
        val progressLock = Mutex()
        var progress: Progress? = null
    }

    @Volatile
    private var assignment: Assignment? = null
    private var monitor: Job? = null
    private var stopped = false

    @Synchronized
    override fun onPartitionsRevoked(partitions: Collection<TopicPartition>) {
        if (stopped) return
        clearAssignment()
        readiness.markInitializing("Kafka partition rebalance in progress")
    }

    private fun clearAssignment() {
        assignment?.initialized?.cancel()
        assignment = null
        monitor?.cancel()
    }

    @Synchronized
    override fun stopped(group: String, destination: String, cause: Throwable) {
        if (group != this.group || destination != topic) return
        stopped = true
        clearAssignment()
        readiness.markUnavailable("Kafka subscription stopped for $topic (${cause.javaClass.simpleName})")
    }

    @Synchronized
    override fun onPartitionsAssigned(partitions: Collection<TopicPartition>) {
        if (stopped) return
        val previous = monitor
        onPartitionsRevoked(emptyList())
        val current = Assignment()
        // vaxcer skips checkpoint restoration on replicas with no local partitions.
        if (partitions.isEmpty()) current.brokerTopicId.complete(null)
        assignment = current
        val assigned = partitions.mapTo(mutableSetOf()) { it.partition() }
        val log = logger()
        monitor = scope.launch {
            previous?.join()
            while (isActive) {
                try {
                    if (!current.initialized.isCompleted) initialize(current, assigned)
                    refresh(current, reloadBarriers = true)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    synchronized(this@ProjectionStateConsumer) {
                        if (assignment === current) readiness.markUnavailable("Failed to check projection progress")
                    }
                    log.warn("Failed to check projection progress for {}", topic, error)
                    if (assigned.isNotEmpty() && current.initialized.completeExceptionally(error)) return@launch
                }
                delay(1.seconds)
            }
        }.also { job -> job.invokeOnCompletion { current.initialized.cancel() } }
    }

    private suspend fun initialize(current: Assignment, assigned: Set<Int>) {
        val brokerTopicId = current.brokerTopicId.await()
        val state = kafkaTopicInspector.inspectProjectionTopic(topic)
        if (brokerTopicId != null && brokerTopicId != state.topicId) {
            throw InvalidKafkaCheckpointException("Kafka topic ID changed while restoring checkpoints for $topic")
        }
        val ranges = state.partitions.map { (id, range) ->
            ProjectionPartitionRange(id, range.startOffset, range.endOffsetExclusive)
        }
        val result = checkpointRepository.initializeAssignment(group, topic, state.topicId.toString(), ranges, assigned)
        synchronized(this) {
            if (assignment !== current) return
            current.topicId = state.topicId
            current.invalid = result.invalidCheckpoint
            readiness.markInitialized()
            current.initialized.complete(result)
        }
    }

    override suspend fun nextOffset(partition: TopicPartition): Long {
        val current = checkNotNull(assignment)
        current.brokerTopicId.complete(null)
        return current.initialized.await().offsetFor(partition)
    }

    override suspend fun nextOffsets(
        partitions: Collection<TopicPartition>,
        topicId: suspend () -> Uuid,
    ): Map<TopicPartition, Long> {
        if (partitions.isEmpty()) return emptyMap()
        val current = checkNotNull(assignment)
        val id = topicId()
        if (id == Uuid.ZERO_UUID) throw InvalidKafkaCheckpointException("Kafka topic ID is unavailable for $topic")
        current.brokerTopicId.complete(id)
        val result = current.initialized.await()
        check(current === assignment) { "Kafka partition assignment changed for $topic" }
        if (current.topicId != id) {
            throw InvalidKafkaCheckpointException("Kafka topic ID changed while restoring checkpoints for $topic")
        }
        return partitions.associateWith { result.offsetFor(it) }
    }

    private fun ProjectionAssignmentResult.offsetFor(partition: TopicPartition): Long {
        val resolution = assigned.getValue(partition.partition())
        if (resolution.invalidCheckpointOffset != null) {
            throw InvalidKafkaCheckpointException(
                "Projection checkpoint requires repair for $group $partition at offset ${resolution.invalidCheckpointOffset}",
            )
        }
        return resolution.seekOffset
    }

    override suspend fun handle(record: ConsumerRecord<ByteArray, ByteArray>) {
        val current = checkNotNull(assignment)
        current.initialized.await()
        try {
            refresh(current, reloadBarriers = false)
            val topicId = synchronized(this) {
                check(current === assignment && !current.invalid) { "Invalid partition assignment for $topic" }
                checkNotNull(current.topicId)
            }
            val checkpoint =
                ProjectionCheckpoint(group, topic, record.partition(), record.offset() + 1, topicId.toString())
            val key = record.key()?.decodeToString()
            val payload = record.value()?.decodeToString()
            val marker = ProjectionSnapshotCompletion.isReserved(key)
            val reason = if (marker) {
                ProjectionSnapshotCompletion.violation(key, payload, topic, record.partition(), expectedSnapshotSource)
                    .also { if (it == null) checkpointRepository.completeSnapshot(checkpoint, record.offset()) }
            } else {
                handler.apply(checkpoint, key, payload)
            }
            if (reason != null) {
                checkpointRepository.quarantineAndAdvance(checkpoint, QuarantinedProjectionRecord(key, payload, reason))
                synchronized(this) {
                    current.invalid = true
                    if (current === assignment) readiness.markUnavailable("Invalid projection record requires repair")
                }
                logger().error(
                    "Quarantine invalid projection record at {}-{}@{}: {}",
                    topic,
                    record.partition(),
                    record.offset(),
                    reason,
                )
            } else {
                recordCommitted(current, checkpoint, if (marker) record.offset() else null)
            }
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                current.failedPartitions.add(record.partition())
                if (current === assignment) readiness.markUnavailable("$topic projection apply failed")
            }
            throw error
        }
    }

    private suspend fun recordCommitted(current: Assignment, checkpoint: ProjectionCheckpoint, markerOffset: Long?) {
        current.progressLock.withLock {
            synchronized(this) {
                if (assignment !== current || current.invalid) return
                current.failedPartitions.remove(checkpoint.partition)
                val progress = current.progress ?: return
                val stored = progress.checkpoints.getValue(checkpoint.partition)
                progress.checkpoints[checkpoint.partition] = stored.copy(
                    nextOffset = maxOf(stored.nextOffset, checkpoint.nextOffset),
                    snapshotCompletedOffset = markerOffset?.let { maxOf(stored.snapshotCompletedOffset ?: -1, it) }
                        ?: stored.snapshotCompletedOffset,
                )
                evaluate(current, progress)
            }
        }
    }

    private suspend fun refresh(current: Assignment, reloadBarriers: Boolean) = current.progressLock.withLock {
        val cachedBarriers = current.progress?.barriers
        current.progress = null
        val checkpoints = checkpointRepository.load(group, topic)
        val barriers = if (reloadBarriers || cachedBarriers == null) {
            checkpointRepository.loadBarriers(group, topic)
        } else {
            cachedBarriers
        }
        val state = kafkaTopicInspector.inspectProjectionTopic(topic)
        synchronized(this) {
            if (assignment !== current) return@withLock
            if (hasRangeViolation(checkpoints, state) || current.topicId != state.topicId) current.invalid = true
            val progress = Progress(checkpoints.toMutableMap(), barriers, state)
            current.progress = progress
            evaluate(current, progress)
        }
    }

    private fun evaluate(current: Assignment, progress: Progress) {
        if (current.invalid || current.failedPartitions.isNotEmpty()) {
            readiness.markUnavailable("$topic consumer is not ready to apply records")
        } else {
            readiness.evaluate(progress.barriers, progress.checkpoints, progress.state)
        }
    }

    private fun hasRangeViolation(checkpoints: Map<Int, ProjectionCheckpoint>, topicState: KafkaTopicState): Boolean =
        checkpoints.keys != topicState.partitions.keys || topicState.partitions.any { (partition, range) ->
            checkpoints[partition]?.let { checkpoint ->
                checkpoint.topicId != topicState.topicId.toString() ||
                    checkpoint.invalidCheckpointOffset != null ||
                    checkpoint.invalidRecordOffset != null ||
                    checkpoint.nextOffset !in range.startOffset..range.endOffsetExclusive
            } ?: true
        }
}
