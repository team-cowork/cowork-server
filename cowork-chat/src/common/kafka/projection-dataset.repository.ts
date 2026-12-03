import {randomUUID} from 'node:crypto';
import {Injectable as injectable} from '@nestjs/common';
import {InjectModel as injectModel} from '@nestjs/mongoose';
import {Model} from 'mongoose';
import {MeetingNoteAttachmentProjection} from '../../chat/schema/meeting-note-attachment-projection.schema.js';
import {ThreadProjection} from '../../chat/schema/thread-projection.schema.js';
import {WebhookProjection} from '../../chat/schema/webhook-projection.schema.js';
import {DmParticipant} from '../../chat/schema/dm-participant.schema.js';
import {ChannelProjection} from '../../chat/schema/channel-projection.schema.js';
import {ChannelAccessProjection} from '../../chat/schema/channel-access-projection.schema.js';
import {ProjectGithubRepoProjection} from '../../chat/schema/project-github-repo-projection.schema.js';
import {ProjectPermissionProjection} from '../../chat/schema/project-permission-projection.schema.js';
import {ProjectProjection} from '../../chat/schema/project-projection.schema.js';
import {TeamMemberProjection} from '../../chat/schema/team-member-projection.schema.js';
import {TeamAccessProjection} from '../../chat/schema/team-access-projection.schema.js';
import {TextChannelSettingProjection} from '../../chat/schema/text-channel-setting-projection.schema.js';
import {TeamSettingProjection} from '../../chat/schema/team-setting-projection.schema.js';
import {UserProfileProjection} from '../../chat/schema/user-profile-projection.schema.js';
import {type Nullable} from '../type/nullable.js';
import {AccountPolicy} from './account-policy.schema.js';
import {
	ProjectionDataset,
	ProjectionDatasetPartitionOffset,
	ProjectionDatasetStatus,
	ProjectionRunMode,
} from './projection-dataset.schema.js';

export type ProjectionStreamName =
	| 'accountPolicy'
	| 'meetingNoteAttachment'
	| 'thread'
	| 'channel'
	| 'project'
	| 'dmParticipant'
	| 'projectPermission'
	| 'projectGithubRepo'
	| 'teamMember'
	| 'teamAccess'
	| 'channelAccess'
	| 'textChannelSetting'
	| 'teamSetting'
	| 'webhook'
	| 'userProfile';

export type ProjectionDatasetState = {
	stream: ProjectionStreamName;
	groupId: string;
	topic: string;
	topicId?: string;
	datasetGeneration: string;
	retirementReason?: string;
	retirementAccepted?: boolean;
	mode: ProjectionRunMode;
	status: ProjectionDatasetStatus;
	reason?: string;
	rebuildRequestedAt?: Date;
	activatedAt?: Date;
	activationDocumentCount: number;
	lastObservedDocumentCount: Nullable<number>;
	baseOffsets: ProjectionDatasetPartitionOffset[];
	targetOffsets: ProjectionDatasetPartitionOffset[];
};

type ProjectionDatasetStream = {
	name: string;
	groupId: string;
	topic: string;
};

@injectable()
export class ProjectionDatasetRepository {
	@injectModel(ProjectionDataset.name)
	private readonly datasets!: Model<ProjectionDataset>;

	@injectModel(AccountPolicy.name)
	private readonly accountPolicy!: Model<AccountPolicy>;

	@injectModel(MeetingNoteAttachmentProjection.name)
	private readonly meetingNoteAttachment!: Model<MeetingNoteAttachmentProjection>;

	@injectModel(ThreadProjection.name)
	private readonly thread!: Model<ThreadProjection>;

	@injectModel(ChannelProjection.name)
	private readonly channel!: Model<ChannelProjection>;

	@injectModel(ProjectProjection.name)
	private readonly project!: Model<ProjectProjection>;

	@injectModel(DmParticipant.name)
	private readonly dmParticipant!: Model<DmParticipant>;

	@injectModel(ProjectPermissionProjection.name)
	private readonly projectPermission!: Model<ProjectPermissionProjection>;

	@injectModel(ProjectGithubRepoProjection.name)
	private readonly projectGithubRepo!: Model<ProjectGithubRepoProjection>;

	@injectModel(TeamMemberProjection.name)
	private readonly teamMember!: Model<TeamMemberProjection>;

	@injectModel(UserProfileProjection.name)
	private readonly userProfile!: Model<UserProfileProjection>;

	@injectModel(TeamAccessProjection.name)
	private readonly teamAccess!: Model<TeamAccessProjection>;

	@injectModel(ChannelAccessProjection.name)
	private readonly channelAccess!: Model<ChannelAccessProjection>;

	@injectModel(TextChannelSettingProjection.name)
	private readonly textChannelSetting!: Model<TextChannelSettingProjection>;

	@injectModel(TeamSettingProjection.name)
	private readonly teamSetting!: Model<TeamSettingProjection>;

	@injectModel(WebhookProjection.name)
	private readonly webhook!: Model<WebhookProjection>;

	private get projectionModels(): Record<ProjectionStreamName, Array<Model<unknown>>> {
		// 컬렉션마다 문서 타입이 달라 공통 연산(count·exists)용 `Model<unknown>`으로 넓힌다.
		const models = {
			accountPolicy: [this.accountPolicy],
			meetingNoteAttachment: [this.meetingNoteAttachment],
			thread: [this.thread],
			channel: [this.channel],
			project: [this.project],
			dmParticipant: [this.dmParticipant],
			projectPermission: [this.projectPermission],
			projectGithubRepo: [this.projectGithubRepo],
			teamMember: [this.teamMember],
			userProfile: [this.userProfile],
			teamAccess: [this.teamAccess],
			channelAccess: [this.channelAccess],
			textChannelSetting: [this.textChannelSetting],
			teamSetting: [this.teamSetting],
			webhook: [this.webhook],
		};
		return models as Record<ProjectionStreamName, Array<Model<unknown>>>;
	}

	private toState(dataset: ProjectionDataset): ProjectionDatasetState {
		return {
			stream: dataset.stream as ProjectionStreamName,
			groupId: dataset.groupId,
			topic: dataset.topic,
			...((dataset.topicId !== null && dataset.topicId !== undefined) && {topicId: dataset.topicId}),
			datasetGeneration: dataset.datasetGeneration,
			...(dataset.retirementReason !== undefined && {retirementReason: dataset.retirementReason}),
			...((dataset.retirementAccepted === true) && {retirementAccepted: true}),
			mode: dataset.mode,
			status: dataset.status,
			...((dataset.reason !== null && dataset.reason !== undefined) && {reason: dataset.reason}),
			...(dataset.rebuildRequestedAt && {rebuildRequestedAt: dataset.rebuildRequestedAt}),
			...(dataset.activatedAt && {activatedAt: dataset.activatedAt}),
			activationDocumentCount: dataset.activationDocumentCount ?? 0,
			lastObservedDocumentCount: dataset.lastObservedDocumentCount ?? null,
			baseOffsets: dataset.baseOffsets ?? [],
			targetOffsets: dataset.targetOffsets ?? [],
		};
	}

	async find(stream: ProjectionStreamName): Promise<ProjectionDatasetState | undefined> {
		const dataset = await this.datasets.findOne({stream}).lean<Nullable<ProjectionDataset>>();
		return dataset ? this.toState(dataset) : undefined;
	}

	async findActiveGeneration(stream: ProjectionStreamName, requiresUnretiredGeneration = false): Promise<string | undefined> {
		const filter = {
			stream, status: 'ACTIVE' as const,
			...(requiresUnretiredGeneration && {retirementReason: {$exists: false}}),
		};
		const dataset = await this.datasets.findOne(filter, {_id: 0, datasetGeneration: 1})
			.read('primary').readConcern('majority').lean<Nullable<Pick<ProjectionDataset, 'datasetGeneration'>>>();
		return dataset?.datasetGeneration;
	}

	async requestTeamSettingRetirement(reason: string): Promise<ProjectionDatasetState> {
		const dataset = await this.datasets.findOneAndUpdate(
			{stream: 'teamSetting', retirementReason: {$exists: false}},
			{$set: {retirementReason: reason}},
			{returnDocument: 'after', writeConcern: {w: 'majority'}},
		).lean<Nullable<ProjectionDataset>>();
		if (dataset) {
			return this.toState(dataset);
		}

		const current = await this.find('teamSetting');
		if (current === undefined) {
			throw new Error('Team setting dataset disappeared before retirement');
		}

		return current;
	}

	async pendingTeamSettingRetirement(): Promise<string | undefined> {
		const dataset = await this.datasets.findOne(
			{stream: 'teamSetting', retirementReason: {$exists: true}, retirementAccepted: {$ne: true}},
			{_id: 0, datasetGeneration: 1},
		).read('primary').readConcern('majority').lean<Nullable<Pick<ProjectionDataset, 'datasetGeneration'>>>();
		return dataset?.datasetGeneration;
	}

	async acceptTeamSettingRetirement(datasetGeneration: string): Promise<void> {
		await this.datasets.updateOne(
			{stream: 'teamSetting', datasetGeneration, retirementReason: {$exists: true}},
			{$set: {retirementAccepted: true}},
			{writeConcern: {w: 'majority'}},
		);
	}

	async createBootstrap(
		stream: ProjectionDatasetStream,
		topicId: string,
		baseOffsets: ProjectionDatasetPartitionOffset[],
		targetOffsets: ProjectionDatasetPartitionOffset[],
	): Promise<ProjectionDatasetState> {
		const datasetGeneration = randomUUID();
		const created = await this.datasets.findOneAndUpdate(
			{stream: stream.name},
			{
				$setOnInsert: {
					stream: stream.name,
					groupId: stream.groupId,
					topic: stream.topic,
					topicId,
					datasetGeneration,
					mode: 'BOOTSTRAP',
					status: 'INITIALIZING',
					reason: null,
					activationDocumentCount: 0,
					baseOffsets,
					targetOffsets,
				},
			},
			{upsert: true, returnDocument: 'after'},
		).lean<ProjectionDataset>();
		return this.toState(created);
	}

	async markRebuildRequired(
		stream: ProjectionDatasetStream,
		reason: string,
		expectedDataset?: Pick<ProjectionDatasetState, 'datasetGeneration' | 'status'>,
	): Promise<ProjectionDatasetState> {
		const dataset = await this.datasets.findOneAndUpdate(
			{
				stream: stream.name,
				...(expectedDataset !== undefined && {
					datasetGeneration: expectedDataset.datasetGeneration,
					status: expectedDataset.status,
				}),
			},
			{
				$set: {
					groupId: stream.groupId,
					topic: stream.topic,
					status: 'REBUILD_REQUIRED',
					reason,
				},
				$setOnInsert: {
					datasetGeneration: randomUUID(),
					mode: 'REBUILD',
					activationDocumentCount: 0,
					baseOffsets: [],
					targetOffsets: [],
				},
			},
			{upsert: expectedDataset === undefined, returnDocument: 'after'},
		).lean<Nullable<ProjectionDataset>>();
		if (!dataset) {
			const current = await this.find(stream.name as ProjectionStreamName);
			if (!current) {
				throw new Error(`Projection dataset disappeared before marking rebuild required: ${stream.name}`);
			}

			return current;
		}

		return this.toState(dataset);
	}

	async requestRebuild(
		stream: ProjectionDatasetStream,
		request: {
			reason: string;
			topicId: string;
			baseOffsets: ProjectionDatasetPartitionOffset[];
			targetOffsets: ProjectionDatasetPartitionOffset[];
		},
		retiredGeneration?: string,
	): Promise<ProjectionDatasetState> {
		if (retiredGeneration === undefined && stream.name === 'teamSetting') {
			throw new Error('Team setting rebuild requires an accepted retirement');
		}

		const {reason, topicId, baseOffsets, targetOffsets} = request;
		const datasetGeneration = randomUUID();
		const dataset = await this.datasets.findOneAndUpdate(
			{
				stream: stream.name,
				...(retiredGeneration !== undefined && {
					datasetGeneration: retiredGeneration, retirementAccepted: true,
				}),
			},
			{
				$set: {
					groupId: stream.groupId,
					topic: stream.topic,
					topicId,
					datasetGeneration,
					...(retiredGeneration !== undefined && {rebuildAuthorizedGeneration: datasetGeneration}),
					mode: 'REBUILD',
					status: 'REBUILD_REQUESTED',
					reason,
					rebuildRequestedAt: new Date(),
					baseOffsets,
					targetOffsets,
				},
				$setOnInsert: {activationDocumentCount: 0},
				$unset: {activatedAt: '', retirementReason: '', retirementAccepted: ''},
			},
			{
				upsert: retiredGeneration === undefined,
				returnDocument: 'after',
				...(retiredGeneration !== undefined && {writeConcern: {w: 'majority' as const}}),
			},
		).lean<Nullable<ProjectionDataset>>();

		if (dataset) {
			return this.toState(dataset);
		}

		const current = await this.find(stream.name as ProjectionStreamName);
		if (current === undefined) {
			throw new Error('Projection dataset disappeared before rebuild');
		}

		return current;
	}

	/**
    Topic UUID가 비어 있거나 이미 같은 값일 때만 기록한다. 다른 writer가 바꾼 generation이나 UUID는 덮어쓰지 않는다.
    */
	async adoptTopicId(
		stream: ProjectionStreamName,
		datasetGeneration: string,
		topicId: string,
	): Promise<ProjectionDatasetState | undefined> {
		const dataset = await this.datasets.findOneAndUpdate(
			{stream, datasetGeneration, topicId: {$in: [null, topicId]}},
			{$set: {topicId}},
			{returnDocument: 'after'},
		).lean<Nullable<ProjectionDataset>>();
		return dataset ? this.toState(dataset) : undefined;
	}

	async tryBeginReset(stream: ProjectionStreamName, datasetGeneration: string): Promise<boolean> {
		const result = await this.datasets.updateOne(
			{
				stream, datasetGeneration, status: 'REBUILD_REQUESTED',
				...(stream === 'teamSetting' && {rebuildAuthorizedGeneration: datasetGeneration}),
			},
			{$set: {status: 'RESETTING'}},
		);
		return result.matchedCount === 1;
	}

	async markRebuilding(stream: ProjectionStreamName, datasetGeneration: string): Promise<void> {
		const result = await this.datasets.updateOne(
			{stream, datasetGeneration, status: 'RESETTING'},
			{$set: {status: 'REBUILDING'}},
		);
		if (result.matchedCount !== 1) {
			throw new Error(`Projection rebuild reset was superseded: ${stream}`);
		}
	}

	async markActive(stream: ProjectionStreamName, datasetGeneration: string): Promise<void> {
		const activationDocumentCount = await this.countProjection(stream);
		const result = await this.datasets.updateOne(
			{stream, datasetGeneration, status: {$in: ['INITIALIZING', 'REBUILDING']}},
			{
				$set: {
					status: 'ACTIVE',
					mode: 'INCREMENTAL',
					reason: null,
					activationDocumentCount,
					lastObservedDocumentCount: activationDocumentCount,
					activatedAt: new Date(),
				},
			},
		);
		if (result.matchedCount !== 1) {
			throw new Error(`Projection dataset activation was superseded: ${stream}`);
		}
	}

	async countProjection(stream: ProjectionStreamName): Promise<number> {
		const counts = await Promise.all(this.projectionModels[stream].map(model => model.countDocuments({})));
		return counts.reduce((total, count) => total + count, 0);
	}

	/**
    주기 점검용 저비용 추정치. 대용량 컬렉션에서 매초 정확한 countDocuments를 도는 부담을 피한다.
    */
	async estimateProjectionCount(stream: ProjectionStreamName): Promise<number> {
		const counts = await Promise.all(
			this.projectionModels[stream].map(async model => model.estimatedDocumentCount()),
		);
		return counts.reduce((total, count) => total + count, 0);
	}

	/**
    진행 중인 rebuild로 datasetGeneration이 바뀐 뒤에는 옛 관측치를 덮어쓰지 않는다.
    */
	async recordObservedDocumentCount(
		stream: ProjectionStreamName,
		datasetGeneration: string,
		count: number,
	): Promise<void> {
		await this.datasets.updateOne(
			{stream, datasetGeneration},
			{$set: {lastObservedDocumentCount: count}},
		);
	}

	/**
    Projection-only collection은 비우고, dmParticipant는 chat 소유 필드를 보존한 tombstone으로 만든다.
    */
	async resetProjection(stream: ProjectionStreamName): Promise<void> {
		const models = this.projectionModels[stream];
		if (stream !== 'dmParticipant') {
			await Promise.all(models.map(async model => model.deleteMany({})));
			return;
		}

		await models[0].updateMany({}, {
			$set: {
				deleted: true,
				sourceOccurredAt: new Date(0),
				sourceVersion: 0n,
			},
		});
	}
}
