import {type Admin, type AdminOptions} from '@platformatic/kafka';
import {type ProjectionAssignmentLease, type ProjectionCheckpointOffset} from './projection-checkpoint.repository.js';
import {type ProjectionDatasetState} from './projection-dataset.repository.js';
import {type ProjectionLag} from './projection-offsets.js';
import {type PartitionFetcher} from './partition-fetcher.js';
import {type ProjectionDatasetStatus, type ProjectionRunMode} from './projection-dataset.schema.js';
import {type ProjectionStream, type StartupPartitionOffset} from './projection-streams.js';

export type AssignmentClaimContext = {
	state: ProjectionCatchupState;
	pending: PendingProjectionAssignment;
	groupGenerationId: number;
	dataset: ProjectionDatasetState;
	topicId: string;
	currentByPartition: Map<number, StartupPartitionOffset>;
};

export type ClaimedAssignment = {
	partition: number;
	target: StartupPartitionOffset;
	lease: ProjectionAssignmentLease;
	checkpoint: ProjectionCheckpointOffset;
};

export type PendingProjectionAssignment = {
	revision: number;
	memberId: string;
	assignedPartitions: number[];
	afterHeartbeatSequence: number;
	groupGenerationId?: number;
	claimInFlight: boolean;
};

export type ProjectionCatchupState = {
	stream: ProjectionStream;
	fetcher: PartitionFetcher;
	targets: StartupPartitionOffset[];
	checkpoints: Map<number, string>;
	checkpointLeases: Map<number, ProjectionAssignmentLease>;
	snapshotBarriers: Map<number, string>;
	invalidRecordOffsets: Map<number, string>;
	snapshotOccurredAt: Map<number, Date>;
	localAssignmentLeases: Map<number, ProjectionAssignmentLease>;
	pendingAssignment?: PendingProjectionAssignment;
	heartbeatSequence: number;
	renewalInFlight: boolean;
	leaseRenewalPaused: boolean;
	assignmentObserved: boolean;
	assignmentRevision: number;
	assignmentTask: Promise<void>;
	dataset: ProjectionDatasetState;
	startOffsets: Map<number, string>;
	activatedDatasetGeneration?: string;
	catchupStartedAt: number;
	lastDocumentCountCheckAt?: number;
	/**
	 Checkpoint가 high-watermark에 못 미친 상태가 시작된 시각과 그때의 목표 offset.
	 */
	lag?: ProjectionLag;
	ready: boolean;
	checkPromise?: Promise<void>;
	pollTimer?: NodeJS.Timeout;
};

export type ProjectionPartitionStatus = {
	partition: number;
	startOffset?: string;
	currentOffset?: string;
	targetOffset: string;
	lowOffset: string;
	lag?: string;
};

export type ProjectionStreamStatus = {
	ready: boolean;
	mode: ProjectionRunMode;
	status: ProjectionDatasetStatus;
	datasetGeneration: string;
	topicId?: string;
	reason?: string;
	retirementReason?: string;
	partitions: ProjectionPartitionStatus[];
};

export type ProjectionAdminConnection = {
	options: AdminOptions;
	admin?: Admin;
};
