package kafka

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/google/uuid"
	segkafka "github.com/segmentio/kafka-go"
	"github.com/twmb/franz-go/pkg/kerr"
	"github.com/twmb/franz-go/pkg/kgo"
	"github.com/twmb/franz-go/pkg/kmsg"

	"github.com/cowork/cowork-notification/internal/config"
	"github.com/cowork/cowork-notification/internal/domain/projection"
)

const (
	projectionRetryDelay        = time.Second
	barrierPollInterval         = time.Second
	projectionMaxBytes          = 10e6
	snapshotMarkerKeyPrefix     = "__cowork_projection_snapshot_complete__:"
	snapshotMarkerEventType     = "PROJECTION_SNAPSHOT_COMPLETED"
	preferenceSnapshotSource    = "cowork-preference"
	userProfileSnapshotSource   = "cowork-user"
	teamLifecycleSnapshotSource = "cowork-team"
)

// projectionLagGrace keeps an already-ready projection ready while it catches up to
// the high-watermark seen when the lag began, as Chat does.
const projectionLagGrace = 30 * time.Second

var snapshotIDPattern = regexp.MustCompile(
	`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-5][0-9a-fA-F]{3}-[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$`,
)

var ErrProjectionCheckpointAheadOfTopic = errors.New("projection checkpoint is ahead of the topic end")
var ErrProjectionCheckpointBehindTopic = errors.New("projection checkpoint is behind the topic start")
var ErrProjectionTopologyChanged = errors.New("projection topic topology changed during the consumer generation")

type ProjectionTopics struct {
	ChannelNotification string
	UserProfile         string
	TeamLifecycle       string
	AccountSetting      string
	TeamSetting         string
}

func (t ProjectionTopics) all() []string {
	return []string{t.ChannelNotification, t.UserProfile, t.TeamLifecycle, t.AccountSetting, t.TeamSetting}
}

func (t ProjectionTopics) expectedSnapshotSource(topic string) (string, bool) {
	switch topic {
	case t.ChannelNotification, t.AccountSetting, t.TeamSetting:
		return preferenceSnapshotSource, true
	case t.UserProfile:
		return userProfileSnapshotSource, true
	case t.TeamLifecycle:
		return teamLifecycleSnapshotSource, true
	default:
		return "", false
	}
}

type projectionReadiness interface {
	Set(bool)
}

type projectionOffsetRange struct {
	First   int64
	End     int64
	TopicID string
}

type projectionOffsetSnapshotter interface {
	Snapshot(
		ctx context.Context,
		topics []string,
	) (map[projection.TopicPartition]projectionOffsetRange, error)
}

type kafkaProjectionOffsetSnapshotter struct {
	client *kgo.Client
}

type projectionBrokerMetadata struct {
	topicIDs          map[string]string
	partitionsByTopic map[string][]int
	partitions        map[projection.TopicPartition]struct{}
}

func newKafkaProjectionOffsetSnapshotter(brokers []string, security config.KafkaSecurity) (*kafkaProjectionOffsetSnapshotter, error) {
	options := append(security.FranzOptions(),
		kgo.SeedBrokers(brokers...),
		kgo.ClientID("cowork-notification-projection-barrier"),
		kgo.RequestTimeoutOverhead(10*time.Second),
	)
	client, err := kgo.NewClient(options...)
	if err != nil {
		return nil, fmt.Errorf("create projection metadata client: %w", err)
	}
	return &kafkaProjectionOffsetSnapshotter{client: client}, nil
}

func (s *kafkaProjectionOffsetSnapshotter) Snapshot(
	ctx context.Context,
	topics []string,
) (map[projection.TopicPartition]projectionOffsetRange, error) {
	snapshotCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	ctx = snapshotCtx

	metadataRequest := kmsg.NewPtrMetadataRequest()
	metadataRequest.AllowAutoTopicCreation = false
	for _, topic := range topics {
		topicName := topic
		metadataRequest.Topics = append(
			metadataRequest.Topics,
			kmsg.MetadataRequestTopic{Topic: &topicName},
		)
	}
	metadata, err := metadataRequest.RequestWith(ctx, s.client)
	if err != nil {
		return nil, fmt.Errorf("load projection topic metadata: %w", err)
	}

	requestedTopics := make(map[string]struct{}, len(topics))
	for _, topic := range topics {
		requestedTopics[topic] = struct{}{}
	}
	brokerMetadata, err := parseProjectionBrokerMetadata(metadata, requestedTopics)
	if err != nil {
		return nil, err
	}

	firstOffsets, err := s.loadOffsets(ctx, brokerMetadata.partitionsByTopic, -2)
	if err != nil {
		return nil, fmt.Errorf("load projection topic start offsets: %w", err)
	}
	endOffsets, err := s.loadOffsets(ctx, brokerMetadata.partitionsByTopic, -1)
	if err != nil {
		return nil, fmt.Errorf("load projection topic end offsets: %w", err)
	}

	verifiedMetadataResponse, err := metadataRequest.RequestWith(ctx, s.client)
	if err != nil {
		return nil, fmt.Errorf("verify projection topic metadata: %w", err)
	}
	verifiedMetadata, err := parseProjectionBrokerMetadata(verifiedMetadataResponse, requestedTopics)
	if err != nil {
		return nil, fmt.Errorf("verify projection topic metadata: %w", err)
	}
	if err := requireStableProjectionBrokerMetadata(brokerMetadata, verifiedMetadata); err != nil {
		return nil, err
	}

	ranges := make(map[projection.TopicPartition]projectionOffsetRange, len(brokerMetadata.partitions))
	for partition := range brokerMetadata.partitions {
		first, firstFound := firstOffsets[partition]
		end, endFound := endOffsets[partition]
		if !firstFound || !endFound {
			return nil, fmt.Errorf("offset response missing %s/%d", partition.Topic, partition.Partition)
		}
		if first < 0 || end < first {
			return nil, fmt.Errorf(
				"invalid offset range for %s/%d: first=%d end=%d",
				partition.Topic,
				partition.Partition,
				first,
				end,
			)
		}
		ranges[partition] = projectionOffsetRange{
			First:   first,
			End:     end,
			TopicID: brokerMetadata.topicIDs[partition.Topic],
		}
	}
	return ranges, nil
}

func parseProjectionBrokerMetadata(
	metadata *kmsg.MetadataResponse,
	requested map[string]struct{},
) (projectionBrokerMetadata, error) {
	result := projectionBrokerMetadata{
		topicIDs:          make(map[string]string, len(requested)),
		partitionsByTopic: make(map[string][]int, len(requested)),
		partitions:        make(map[projection.TopicPartition]struct{}),
	}
	for _, topic := range metadata.Topics {
		if topic.Topic == nil {
			return projectionBrokerMetadata{}, errors.New("projection metadata response omitted a topic name")
		}
		topicName := *topic.Topic
		if _, ok := requested[topicName]; !ok {
			return projectionBrokerMetadata{}, fmt.Errorf("projection metadata returned unexpected topic %s", topicName)
		}
		if _, duplicate := result.topicIDs[topicName]; duplicate {
			return projectionBrokerMetadata{}, fmt.Errorf("projection metadata returned duplicate topic %s", topicName)
		}
		if kafkaErr := kerr.ErrorForCode(topic.ErrorCode); kafkaErr != nil {
			return projectionBrokerMetadata{}, fmt.Errorf("load metadata for topic %s: %w", topicName, kafkaErr)
		}
		topicUUID := uuid.UUID(topic.TopicID)
		if topicUUID == uuid.Nil {
			return projectionBrokerMetadata{}, fmt.Errorf(
				"load metadata for topic %s: broker did not return a topic UUID; Kafka 2.8+ is required",
				topicName,
			)
		}
		result.topicIDs[topicName] = topicUUID.String()
		if len(topic.Partitions) == 0 {
			return projectionBrokerMetadata{}, fmt.Errorf("projection topic %s has no partitions", topicName)
		}
		for _, partition := range topic.Partitions {
			if kafkaErr := kerr.ErrorForCode(partition.ErrorCode); kafkaErr != nil {
				return projectionBrokerMetadata{}, fmt.Errorf(
					"load metadata for %s/%d: %w",
					topicName,
					partition.Partition,
					kafkaErr,
				)
			}
			partitionID := int(partition.Partition)
			tp := projection.TopicPartition{Topic: topicName, Partition: partitionID}
			if _, duplicate := result.partitions[tp]; duplicate {
				return projectionBrokerMetadata{}, fmt.Errorf(
					"projection metadata returned duplicate partition %s/%d",
					topicName,
					partitionID,
				)
			}
			result.partitionsByTopic[topicName] = append(result.partitionsByTopic[topicName], partitionID)
			result.partitions[tp] = struct{}{}
		}
	}
	if len(result.topicIDs) != len(requested) {
		return projectionBrokerMetadata{}, errors.New("projection metadata response is missing a requested topic")
	}
	return result, nil
}

func requireStableProjectionBrokerMetadata(before, after projectionBrokerMetadata) error {
	if len(before.topicIDs) != len(after.topicIDs) {
		return fmt.Errorf(
			"%w while capturing broker offsets: topic count changed from %d to %d",
			ErrProjectionTopologyChanged,
			len(before.topicIDs),
			len(after.topicIDs),
		)
	}
	for topic, topicID := range before.topicIDs {
		if after.topicIDs[topic] != topicID {
			return fmt.Errorf(
				"%w while capturing broker offsets: %s topic UUID changed",
				projection.ErrTopicGenerationMismatch,
				topic,
			)
		}
	}
	if len(before.partitions) != len(after.partitions) {
		return fmt.Errorf(
			"%w while capturing broker offsets: partitions changed from %d to %d",
			ErrProjectionTopologyChanged,
			len(before.partitions),
			len(after.partitions),
		)
	}
	for partition := range before.partitions {
		if _, found := after.partitions[partition]; !found {
			return fmt.Errorf(
				"%w while capturing broker offsets: partition %s/%d changed",
				ErrProjectionTopologyChanged,
				partition.Topic,
				partition.Partition,
			)
		}
	}
	return nil
}

func (s *kafkaProjectionOffsetSnapshotter) loadOffsets(
	ctx context.Context,
	partitionsByTopic map[string][]int,
	timestamp int64,
) (map[projection.TopicPartition]int64, error) {
	request := kmsg.NewPtrListOffsetsRequest()
	for topic, partitions := range partitionsByTopic {
		requestTopic := kmsg.NewListOffsetsRequestTopic()
		requestTopic.Topic = topic
		for _, partition := range partitions {
			requestPartition := kmsg.NewListOffsetsRequestTopicPartition()
			requestPartition.Partition = int32(partition)
			requestPartition.Timestamp = timestamp
			requestTopic.Partitions = append(requestTopic.Partitions, requestPartition)
		}
		request.Topics = append(request.Topics, requestTopic)
	}
	response, err := request.RequestWith(ctx, s.client)
	if err != nil {
		return nil, err
	}
	offsets := make(map[projection.TopicPartition]int64)
	for _, topic := range response.Topics {
		for _, partition := range topic.Partitions {
			if kafkaErr := kerr.ErrorForCode(partition.ErrorCode); kafkaErr != nil {
				return nil, fmt.Errorf("load offset for %s/%d: %w", topic.Topic, partition.Partition, kafkaErr)
			}
			tp := projection.TopicPartition{Topic: topic.Topic, Partition: int(partition.Partition)}
			if _, exists := offsets[tp]; exists {
				return nil, fmt.Errorf("duplicate offset response for %s/%d", tp.Topic, tp.Partition)
			}
			offsets[tp] = partition.Offset
		}
	}
	return offsets, nil
}

func (s *kafkaProjectionOffsetSnapshotter) Close() {
	s.client.Close()
}

type ProjectionConsumer struct {
	security       config.KafkaSecurity
	brokers        []string
	groupID        string
	topics         ProjectionTopics
	group          *segkafka.ConsumerGroup
	store          projection.AtomicStore
	snapshotter    projectionOffsetSnapshotter
	readiness      projectionReadiness
	closeOnce      sync.Once
	readinessMu    sync.Mutex
	readinessEpoch uint64
}

func NewProjectionConsumer(
	security config.KafkaSecurity,
	brokers string,
	groupID string,
	topics ProjectionTopics,
	store projection.AtomicStore,
	readiness projectionReadiness,
) (*ProjectionConsumer, error) {
	brokerList := splitBrokerList(brokers)
	snapshotter, err := newKafkaProjectionOffsetSnapshotter(brokerList, security)
	if err != nil {
		return nil, err
	}
	group, err := segkafka.NewConsumerGroup(segkafka.ConsumerGroupConfig{
		Dialer:                security.Dialer(),
		ID:                    groupID,
		Brokers:               brokerList,
		Topics:                topics.all(),
		StartOffset:           segkafka.FirstOffset,
		WatchPartitionChanges: true,
	})
	if err != nil {
		snapshotter.Close()
		return nil, fmt.Errorf("create notification projection consumer group: %w", err)
	}
	return &ProjectionConsumer{
		security:    security,
		brokers:     brokerList,
		groupID:     groupID,
		topics:      topics,
		group:       group,
		store:       store,
		snapshotter: snapshotter,
		readiness:   readiness,
	}, nil
}

func (c *ProjectionConsumer) Start(ctx context.Context) {
	defer c.readiness.Set(false)
	for {
		generation, err := c.group.Next(ctx)
		if err != nil {
			if ctx.Err() != nil || errors.Is(err, segkafka.ErrGroupClosed) {
				return
			}
			slog.Error("projection consumer group failed", "err", err)
			if !waitForRetry(ctx) {
				return
			}
			continue
		}

		c.readiness.Set(false)
		generation.Start(func(generationCtx context.Context) {
			c.consumeGeneration(generationCtx, generation)
		})
	}
}

func (c *ProjectionConsumer) consumeGeneration(
	ctx context.Context,
	generation *segkafka.Generation,
) {
	consumerCtx, cancel := context.WithCancel(ctx)
	defer cancel()

	ranges, ok := c.snapshotWithRetry(consumerCtx)
	if !ok || !c.initializeCheckpoints(consumerCtx, ranges) {
		return
	}

	var readers sync.WaitGroup
	var pending sync.Map
	for topic, topicAssignments := range generation.Assignments {
		for _, assignment := range topicAssignments {
			partition := projection.TopicPartition{Topic: topic, Partition: assignment.ID}
			offsetRange, exists := ranges[partition]
			if !exists {
				slog.Error("assigned projection partition missing from barrier", "topic", topic, "partition", assignment.ID)
				continue
			}
			readers.Add(1)
			go func() {
				defer readers.Done()
				defer cancel()
				c.consumePartition(consumerCtx, &pending, partition, offsetRange)
			}()
		}
	}

	readers.Add(1)
	go func() {
		defer readers.Done()
		defer cancel()
		commitProjectionOffsets(consumerCtx, generation, &pending)
	}()
	c.monitorBarrier(consumerCtx, ranges)
	cancel()
	readers.Wait()
	c.readiness.Set(false)
}

func (c *ProjectionConsumer) snapshotWithRetry(
	ctx context.Context,
) (map[projection.TopicPartition]projectionOffsetRange, bool) {
	for {
		ranges, err := c.snapshotter.Snapshot(ctx, c.topics.all())
		if err == nil {
			return ranges, true
		}
		if ctx.Err() != nil {
			return nil, false
		}
		slog.Error("projection high-watermark capture failed; retrying", "err", err)
		if !waitForRetry(ctx) {
			return nil, false
		}
	}
}

func (c *ProjectionConsumer) initializeCheckpoints(
	ctx context.Context,
	ranges map[projection.TopicPartition]projectionOffsetRange,
) bool {
	for partition, offsetRange := range ranges {
		if _, ok := c.resumeWithRetry(ctx, partition, offsetRange, true); !ok {
			return false
		}
	}
	return true
}

// Readers publish only durable offsets. Each tick sends one request for the current generation.
func commitProjectionOffsets(ctx context.Context, generation *segkafka.Generation, pending *sync.Map) {
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
		offsets := make(map[string]map[int]int64)
		pending.Range(func(key, value any) bool {
			partition := key.(projection.TopicPartition)
			if offsets[partition.Topic] == nil {
				offsets[partition.Topic] = make(map[int]int64)
			}
			offsets[partition.Topic][partition.Partition] = value.(int64)
			return true
		})
		if len(offsets) == 0 {
			continue
		}
		if err := generation.CommitOffsets(offsets); err != nil {
			if ctx.Err() != nil || errors.Is(err, segkafka.ErrGenerationEnded) ||
				errors.Is(err, segkafka.IllegalGeneration) || errors.Is(err, segkafka.UnknownMemberId) ||
				errors.Is(err, segkafka.RebalanceInProgress) {
				return
			}
			slog.Error("projection offset commit failed; retrying", "group", generation.GroupID, "err", err)
			continue
		}
		for topic, partitions := range offsets {
			for partition, offset := range partitions {
				pending.CompareAndDelete(projection.TopicPartition{Topic: topic, Partition: partition}, offset)
			}
		}
	}
}

func (c *ProjectionConsumer) consumePartition(
	ctx context.Context,
	pending *sync.Map,
	partition projection.TopicPartition,
	offsetRange projectionOffsetRange,
) {
	nextOffset, ok := c.resumeWithRetry(ctx, partition, offsetRange, false)
	if !ok {
		return
	}
	reader := segkafka.NewReader(segkafka.ReaderConfig{
		Dialer:    c.security.Dialer(),
		Brokers:   c.brokers,
		Topic:     partition.Topic,
		Partition: partition.Partition,
		MinBytes:  1,
		MaxBytes:  projectionMaxBytes,
	})
	defer func() { _ = reader.Close() }()
	if err := reader.SetOffset(nextOffset); err != nil {
		slog.Error(
			"projection checkpoint seek failed",
			"topic", partition.Topic,
			"partition", partition.Partition,
			"offset", nextOffset,
			"err", err,
		)
		return
	}

	pending.Store(partition, nextOffset)
	for ctx.Err() == nil {
		message, err := reader.ReadMessage(ctx)
		if err != nil {
			if ctx.Err() != nil || errors.Is(err, segkafka.ErrGenerationEnded) {
				return
			}
			slog.Error(
				"projection event fetch failed; retrying",
				"topic", partition.Topic,
				"partition", partition.Partition,
				"err", err,
			)
			if !waitForRetry(ctx) {
				return
			}
			continue
		}
		if !c.processWithRetry(ctx, message, offsetRange.TopicID) {
			return
		}
		pending.Store(partition, message.Offset+1)
	}
}

// resumeWithRetry loads the partition checkpoint and returns its resume offset, retrying
// until the checkpoint is valid. With advance, it also stores the resume offset when it differs.
func (c *ProjectionConsumer) resumeWithRetry(
	ctx context.Context,
	partition projection.TopicPartition,
	offsetRange projectionOffsetRange,
	advance bool,
) (int64, bool) {
	refusal, failure := "refusing seek", "projection checkpoint load failed; retrying"
	if advance {
		refusal, failure = "refusing readiness and seek", "projection checkpoint initialization failed; retrying"
	}
	for {
		checkpoint, found, err := c.store.LoadCheckpoint(
			ctx,
			c.groupID,
			partition.Topic,
			partition.Partition,
		)
		nextOffset := checkpoint.NextOffset
		var resumeOffset int64
		if err == nil {
			resumeOffset, err = projectionCheckpointResumeOffset(checkpoint, found, offsetRange)
		}
		if err == nil && advance && (!found || resumeOffset != nextOffset) {
			err = c.store.AdvanceCheckpoint(ctx, projection.Checkpoint{
				ConsumerGroup: c.groupID,
				Topic:         partition.Topic,
				Partition:     partition.Partition,
				TopicID:       offsetRange.TopicID,
				NextOffset:    resumeOffset,
			})
		}
		if err == nil {
			return resumeOffset, true
		}
		if ctx.Err() != nil {
			return 0, false
		}
		if errors.Is(err, projection.ErrTopicGenerationMismatch) {
			slog.Error(
				"projection topic generation changed; "+refusal,
				"topic", partition.Topic,
				"partition", partition.Partition,
				"checkpointTopicId", checkpoint.TopicID,
				"brokerTopicId", offsetRange.TopicID,
				"action", "rebuild projection tables and shared checkpoints together; do not reset offsets alone",
			)
		} else if errors.Is(err, ErrProjectionCheckpointAheadOfTopic) {
			slog.Error(
				"projection checkpoint is ahead of Kafka; "+refusal,
				"topic", partition.Topic,
				"partition", partition.Partition,
				"checkpoint", nextOffset,
				"topicEnd", offsetRange.End,
				"action", "rebuild projection tables and shared checkpoints together; do not reset offsets alone",
			)
		} else if errors.Is(err, ErrProjectionCheckpointBehindTopic) {
			slog.Error(
				"projection checkpoint is behind Kafka retention; "+refusal,
				"topic", partition.Topic,
				"partition", partition.Partition,
				"checkpoint", nextOffset,
				"topicStart", offsetRange.First,
				"action", "rebuild the projection and reset its shared checkpoint together",
			)
		} else {
			slog.Error(failure, "topic", partition.Topic, "partition", partition.Partition, "err", err)
		}
		if !waitForRetry(ctx) {
			return 0, false
		}
	}
}

func projectionCheckpointResumeOffset(
	checkpoint projection.CheckpointState,
	found bool,
	offsetRange projectionOffsetRange,
) (int64, error) {
	if offsetRange.TopicID == "" {
		return 0, fmt.Errorf("%w: broker topic UUID is empty", projection.ErrTopicGenerationMismatch)
	}
	if found && checkpoint.TopicID != offsetRange.TopicID {
		return 0, fmt.Errorf(
			"%w: checkpointTopicId=%q brokerTopicId=%q",
			projection.ErrTopicGenerationMismatch,
			checkpoint.TopicID,
			offsetRange.TopicID,
		)
	}
	nextOffset := checkpoint.NextOffset
	if found && nextOffset < offsetRange.First {
		return 0, fmt.Errorf(
			"%w: checkpoint=%d topicStart=%d",
			ErrProjectionCheckpointBehindTopic,
			nextOffset,
			offsetRange.First,
		)
	}
	if found && nextOffset > offsetRange.End {
		return 0, fmt.Errorf(
			"%w: checkpoint=%d topicEnd=%d",
			ErrProjectionCheckpointAheadOfTopic,
			nextOffset,
			offsetRange.End,
		)
	}
	if !found {
		return offsetRange.First, nil
	}
	return nextOffset, nil
}

func (c *ProjectionConsumer) processWithRetry(
	ctx context.Context,
	message segkafka.Message,
	topicID string,
) bool {
	checkpoint := projection.Checkpoint{
		ConsumerGroup: c.groupID,
		Topic:         message.Topic,
		Partition:     message.Partition,
		TopicID:       topicID,
		NextOffset:    message.Offset + 1,
	}
	for {
		err := c.handleWithCheckpoint(ctx, message, checkpoint)
		if err == nil {
			return true
		}
		if errors.Is(err, projection.ErrInvalidEvent) {
			_, latchStateGap := c.topics.expectedSnapshotSource(message.Topic)
			readinessClosed := false
			for {
				stale, preflightErr := c.invalidRecordAlreadyProcessed(ctx, checkpoint, message.Offset)
				if preflightErr == nil {
					if stale {
						slog.Warn(
							"stale invalid projection event ignored",
							"topic", message.Topic,
							"partition", message.Partition,
							"offset", message.Offset,
						)
						return true
					}
					break
				}
				if latchStateGap && !readinessClosed {
					c.closeReadinessForStateGap()
					readinessClosed = true
				}
				if ctx.Err() != nil {
					return false
				}
				slog.Error(
					"projection checkpoint preflight failed; retrying",
					"topic", message.Topic,
					"partition", message.Partition,
					"offset", message.Offset,
					"err", preflightErr,
				)
				if !waitForRetry(ctx) {
					return false
				}
			}
			if latchStateGap && !readinessClosed {
				c.closeReadinessForStateGap()
			}
			record := projection.InvalidRecord{
				Checkpoint:    checkpoint,
				Key:           append([]byte(nil), message.Key...),
				Payload:       append([]byte(nil), message.Value...),
				Reason:        err.Error(),
				LatchStateGap: latchStateGap,
			}
			for {
				if quarantineErr := c.store.QuarantineWithCheckpoint(ctx, record); quarantineErr == nil {
					slog.Error(
						"invalid projection event quarantined",
						"topic", message.Topic,
						"partition", message.Partition,
						"offset", message.Offset,
						"reason", err,
					)
					return true
				} else if ctx.Err() == nil {
					slog.Error(
						"projection dead-letter/checkpoint transaction failed; retrying",
						"topic", message.Topic,
						"partition", message.Partition,
						"offset", message.Offset,
						"err", quarantineErr,
					)
				}
				if !waitForRetry(ctx) {
					return false
				}
			}
		}

		if ctx.Err() != nil {
			return false
		}
		slog.Error(
			"projection/checkpoint transaction failed; retrying",
			"topic", message.Topic,
			"partition", message.Partition,
			"offset", message.Offset,
			"err", err,
		)
		if !waitForRetry(ctx) {
			return false
		}
	}
}

func (c *ProjectionConsumer) invalidRecordAlreadyProcessed(
	ctx context.Context,
	checkpoint projection.Checkpoint,
	recordOffset int64,
) (bool, error) {
	stored, found, err := c.store.LoadCheckpoint(
		ctx,
		checkpoint.ConsumerGroup,
		checkpoint.Topic,
		checkpoint.Partition,
	)
	if err != nil || !found {
		return false, err
	}
	if stored.TopicID != checkpoint.TopicID {
		return false, fmt.Errorf(
			"%w: checkpointTopicId=%q brokerTopicId=%q",
			projection.ErrTopicGenerationMismatch,
			stored.TopicID,
			checkpoint.TopicID,
		)
	}
	return recordOffset < stored.NextOffset, nil
}

func (c *ProjectionConsumer) handleWithCheckpoint(
	ctx context.Context,
	message segkafka.Message,
	checkpoint projection.Checkpoint,
) error {
	expectedSource, found := c.topics.expectedSnapshotSource(message.Topic)
	if !found {
		return fmt.Errorf("%w: unsupported topic %q", projection.ErrInvalidEvent, message.Topic)
	}
	isMarker, marker, err := parseSnapshotMarker(message, expectedSource)
	if err != nil {
		return err
	}
	if isMarker {
		return c.store.RecordSnapshotMarkerWithCheckpoint(ctx, checkpoint, marker)
	}

	switch message.Topic {
	case c.topics.ChannelNotification:
		var event projection.ChannelNotificationEvent
		if err := json.Unmarshal(message.Value, &event); err != nil {
			return invalidJSON(message.Topic, err)
		}
		if string(message.Key) != fmt.Sprintf("%d:%d", event.AccountID, event.ChannelID) {
			return invalidKey(message.Topic, message.Key)
		}
		return c.store.ApplyWithCheckpoint(ctx, checkpoint, func(store projection.Store) error {
			return projection.NewService(store).ApplyChannelNotification(ctx, event)
		})
	case c.topics.UserProfile:
		var event projection.UserProfileEvent
		if err := json.Unmarshal(message.Value, &event); err != nil {
			return invalidJSON(message.Topic, err)
		}
		if string(message.Key) != fmt.Sprintf("%d", event.UserID) {
			return invalidKey(message.Topic, message.Key)
		}
		return c.store.ApplyWithCheckpoint(ctx, checkpoint, func(store projection.Store) error {
			return projection.NewService(store).ApplyUserProfile(ctx, event)
		})
	case c.topics.TeamLifecycle:
		var event projection.TeamLifecycleEvent
		if err := json.Unmarshal(message.Value, &event); err != nil {
			return invalidJSON(message.Topic, err)
		}
		if string(message.Key) != fmt.Sprintf("%d", event.TeamID) {
			return invalidKey(message.Topic, message.Key)
		}
		return c.store.ApplyWithCheckpoint(ctx, checkpoint, func(store projection.Store) error {
			return projection.NewService(store).ApplyTeamLifecycle(ctx, event)
		})
	case c.topics.AccountSetting:
		var event projection.AccountSettingEvent
		if err := json.Unmarshal(message.Value, &event); err != nil {
			return invalidJSON(message.Topic, err)
		}
		if string(message.Key) != fmt.Sprintf("%d", event.AccountID) {
			return invalidKey(message.Topic, message.Key)
		}
		return c.store.ApplyWithCheckpoint(ctx, checkpoint, func(store projection.Store) error {
			return projection.NewService(store).ApplyAccountSetting(ctx, event)
		})
	case c.topics.TeamSetting:
		var event projection.TeamSettingEvent
		if err := json.Unmarshal(message.Value, &event); err != nil {
			return invalidJSON(message.Topic, err)
		}
		if string(message.Key) != fmt.Sprintf("%d", event.TeamID) {
			return invalidKey(message.Topic, message.Key)
		}
		return c.store.ApplyWithCheckpoint(ctx, checkpoint, func(store projection.Store) error {
			return projection.NewService(store).ApplyTeamSetting(ctx, event)
		})
	default:
		return fmt.Errorf("%w: unsupported topic %q", projection.ErrInvalidEvent, message.Topic)
	}
}

func (c *ProjectionConsumer) monitorBarrier(
	ctx context.Context,
	startupRanges map[projection.TopicPartition]projectionOffsetRange,
) {
	partitions := make([]projection.TopicPartition, 0, len(startupRanges))
	for partition := range startupRanges {
		partitions = append(partitions, partition)
	}
	ticker := time.NewTicker(barrierPollInterval)
	defer ticker.Stop()
	// wasReady is true only when the previous poll published ready in readyEpoch.
	// A state gap changes the epoch, so it never inherits the lag grace.
	wasReady := false
	var readyEpoch uint64
	var lagTargets map[projection.TopicPartition]projectionOffsetRange
	var lagSince time.Time
	for {
		readinessEpoch := c.currentReadinessEpoch()
		// Checkpoints can advance while polling. Read them before the broker end offsets.
		checkpoints, err := c.store.LoadCheckpoints(ctx, c.groupID, partitions)
		currentRanges, rangeErr := c.snapshotter.Snapshot(ctx, c.topics.all())
		if rangeErr != nil {
			wasReady, lagTargets = false, nil
			c.readiness.Set(false)
			if ctx.Err() == nil {
				slog.Error("projection current high-watermark check failed; retrying", "err", rangeErr)
			}
		} else if topologyErr := requireSameProjectionTopologyAndGeneration(startupRanges, currentRanges); topologyErr != nil {
			c.readiness.Set(false)
			if ctx.Err() == nil {
				slog.Error(
					"projection topic generation or topology changed; refusing readiness and stopping readers",
					"err", topologyErr,
					"action", "rebuild projection tables and shared checkpoints together on generation change",
				)
			}
			return
		} else {
			ready := false
			now := time.Now()
			switch {
			case err != nil || !projectionCheckpointsValid(currentRanges, checkpoints):
				lagTargets = nil
			case projectionCheckpointsReached(currentRanges, checkpoints):
				ready, lagTargets = true, nil
			case !wasReady || readyEpoch != readinessEpoch:
				lagTargets = nil
			case lagTargets == nil || projectionCheckpointsReached(lagTargets, checkpoints):
				// Continuous writes keep the current high-watermark ahead, so reaching the
				// previous target counts as keeping up and starts a new grace window.
				ready, lagTargets, lagSince = true, currentRanges, now
			case now.Sub(lagSince) < projectionLagGrace:
				ready = true
			default:
				lagTargets = nil
				if ctx.Err() == nil {
					slog.Warn(
						"close projection readiness after lag grace expired",
						"grace", projectionLagGrace,
					)
				}
			}
			wasReady = c.publishReadiness(readinessEpoch, ready)
			readyEpoch = readinessEpoch
			if err != nil && ctx.Err() == nil {
				slog.Error("projection barrier check failed; retrying", "err", err)
			}
		}

		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

func (c *ProjectionConsumer) closeReadinessForStateGap() {
	c.readinessMu.Lock()
	defer c.readinessMu.Unlock()
	c.readinessEpoch++
	c.readiness.Set(false)
}

func (c *ProjectionConsumer) currentReadinessEpoch() uint64 {
	c.readinessMu.Lock()
	defer c.readinessMu.Unlock()
	return c.readinessEpoch
}

func (c *ProjectionConsumer) publishReadiness(epoch uint64, ready bool) bool {
	c.readinessMu.Lock()
	defer c.readinessMu.Unlock()
	if epoch != c.readinessEpoch {
		ready = false
	}
	c.readiness.Set(ready)
	return ready
}

func (c *ProjectionConsumer) Close() error {
	var err error
	c.closeOnce.Do(func() {
		err = c.group.Close()
		if snapshotter, ok := c.snapshotter.(*kafkaProjectionOffsetSnapshotter); ok {
			snapshotter.Close()
		}
	})
	return err
}

// projectionCheckpointsValid checks every barrier condition except lag:
// a checkpoint may trail the high-watermark, but nothing else may be wrong.
func projectionCheckpointsValid(
	ranges map[projection.TopicPartition]projectionOffsetRange,
	checkpoints map[projection.TopicPartition]projection.CheckpointState,
) bool {
	for partition, offsetRange := range ranges {
		checkpoint, found := checkpoints[partition]
		if !found || offsetRange.TopicID == "" || checkpoint.TopicID != offsetRange.TopicID ||
			checkpoint.NextOffset > offsetRange.End || checkpoint.InvalidRecordOffset != nil {
			return false
		}
		markerOffset := checkpoint.SnapshotCompletedOffset
		if markerOffset == nil || *markerOffset < offsetRange.First || *markerOffset >= checkpoint.NextOffset {
			return false
		}
	}
	return true
}

func projectionCheckpointsReached(
	targets map[projection.TopicPartition]projectionOffsetRange,
	checkpoints map[projection.TopicPartition]projection.CheckpointState,
) bool {
	for partition, target := range targets {
		checkpoint, found := checkpoints[partition]
		if !found || checkpoint.NextOffset < target.End {
			return false
		}
	}
	return true
}

func requireSameProjectionTopologyAndGeneration(
	left map[projection.TopicPartition]projectionOffsetRange,
	right map[projection.TopicPartition]projectionOffsetRange,
) error {
	if len(left) != len(right) {
		return fmt.Errorf(
			"%w: partitions changed from %d to %d",
			ErrProjectionTopologyChanged,
			len(left),
			len(right),
		)
	}
	for partition, leftRange := range left {
		rightRange, found := right[partition]
		if !found {
			return fmt.Errorf(
				"%w: partition %s/%d disappeared",
				ErrProjectionTopologyChanged,
				partition.Topic,
				partition.Partition,
			)
		}
		if leftRange.TopicID == "" || rightRange.TopicID != leftRange.TopicID {
			return fmt.Errorf(
				"%w: %s/%d expectedTopicId=%q currentTopicId=%q",
				projection.ErrTopicGenerationMismatch,
				partition.Topic,
				partition.Partition,
				leftRange.TopicID,
				rightRange.TopicID,
			)
		}
	}
	return nil
}

type snapshotMarkerPayload struct {
	EventType  string `json:"eventType"`
	Topic      string `json:"topic"`
	Partition  *int   `json:"partition"`
	SnapshotID string `json:"snapshotId"`
	OccurredAt string `json:"occurredAt"`
	Source     string `json:"source"`
}

func parseSnapshotMarker(
	message segkafka.Message,
	expectedSource string,
) (bool, projection.SnapshotMarkerReceipt, error) {
	key := string(message.Key)
	keyCandidate := strings.HasPrefix(key, snapshotMarkerKeyPrefix)

	var marker snapshotMarkerPayload
	if err := json.Unmarshal(message.Value, &marker); err != nil {
		if keyCandidate {
			return true, projection.SnapshotMarkerReceipt{}, invalidJSON(message.Topic, err)
		}
		return false, projection.SnapshotMarkerReceipt{}, nil
	}
	if !keyCandidate && marker.EventType != snapshotMarkerEventType {
		return false, projection.SnapshotMarkerReceipt{}, nil
	}

	expectedKey := fmt.Sprintf("%s%d", snapshotMarkerKeyPrefix, message.Partition)
	if key != expectedKey {
		return true, projection.SnapshotMarkerReceipt{}, fmt.Errorf(
			"%w: snapshot marker key %q does not match %q",
			projection.ErrInvalidEvent,
			key,
			expectedKey,
		)
	}
	if marker.EventType != snapshotMarkerEventType ||
		marker.Topic != message.Topic ||
		marker.Partition == nil ||
		*marker.Partition != message.Partition {
		return true, projection.SnapshotMarkerReceipt{}, fmt.Errorf(
			"%w: invalid snapshot marker routing contract",
			projection.ErrInvalidEvent,
		)
	}
	if !snapshotIDPattern.MatchString(marker.SnapshotID) {
		return true, projection.SnapshotMarkerReceipt{}, fmt.Errorf(
			"%w: invalid snapshot marker snapshotId",
			projection.ErrInvalidEvent,
		)
	}
	parsedSnapshotID, err := uuid.Parse(marker.SnapshotID)
	if err != nil || parsedSnapshotID == uuid.Nil {
		return true, projection.SnapshotMarkerReceipt{}, fmt.Errorf(
			"%w: invalid snapshot marker snapshotId",
			projection.ErrInvalidEvent,
		)
	}
	occurredAt, err := time.Parse(time.RFC3339Nano, marker.OccurredAt)
	if err != nil || marker.Source != expectedSource {
		return true, projection.SnapshotMarkerReceipt{}, fmt.Errorf(
			"%w: invalid snapshot marker metadata",
			projection.ErrInvalidEvent,
		)
	}
	return true, projection.SnapshotMarkerReceipt{
		Offset:     message.Offset,
		SnapshotID: parsedSnapshotID.String(),
		Source:     marker.Source,
		OccurredAt: occurredAt.UTC(),
	}, nil
}

func invalidJSON(topic string, err error) error {
	return fmt.Errorf("%w: topic %s JSON: %v", projection.ErrInvalidEvent, topic, err)
}

func invalidKey(topic string, key []byte) error {
	return fmt.Errorf("%w: topic %s key %q does not match payload", projection.ErrInvalidEvent, topic, key)
}

func splitBrokerList(brokers string) []string {
	parts := strings.Split(brokers, ",")
	result := make([]string, 0, len(parts))
	for _, broker := range parts {
		if trimmed := strings.TrimSpace(broker); trimmed != "" {
			result = append(result, trimmed)
		}
	}
	return result
}

func waitForRetry(ctx context.Context) bool {
	timer := time.NewTimer(projectionRetryDelay)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-timer.C:
		return true
	}
}
