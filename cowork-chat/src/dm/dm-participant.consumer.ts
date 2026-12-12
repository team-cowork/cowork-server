import {
	Injectable as injectable,
	OnModuleDestroy,
	OnModuleInit,
	Logger,
} from '@nestjs/common';
import {ConfigService} from '@nestjs/config';
import {InjectModel as injectModel} from '@nestjs/mongoose';
import {Model} from 'mongoose';
import {Server} from 'socket.io';
import {DmParticipant} from '../chat/schema/dm-participant.schema.js';
import {parseEventTime} from '../common/util/event-time.util.js';
import {isSafePositiveInteger} from '../common/util/safe-integer.util.js';
import {CHANNEL_PERMISSION_STREAMS, PROJECTION_STREAMS, ProjectionReadinessService} from '../common/kafka/projection-readiness.service.js';
import {ProjectionContractError} from '../common/kafka/projection-message.processor.js';
import {
	deletedProjectionCondition,
	isProjectionUpdateApplied,
	projectionSourceVersion,
	projectionTimestampFields,
	PROJECTION_EPOCH,
} from '../chat/repository/versioned-projection.util.js';
import {startProjectionConsumer} from '../common/kafka/projection-consumer.js';
import {type KafkaConsumerHandle} from '../common/kafka/partition-fetcher.js';
import {DmParticipantEvent} from './event/dm-participant.event.js';

@injectable()
export class DmParticipantConsumer implements OnModuleInit, OnModuleDestroy {
	private readonly logger = new Logger(DmParticipantConsumer.name);
	private consumer?: KafkaConsumerHandle;
	private io?: Server;
	private readAccessEvaluator?: (channelId: number, userId: number) => Promise<boolean>;
	private readableEmitter?: (channelId: number, event: string, payload: unknown) => Promise<void>;

	constructor(
		@injectModel(DmParticipant.name) private readonly memberModel: Model<DmParticipant>,
		private readonly configService: ConfigService,
		private readonly projectionReadiness: ProjectionReadinessService,
	) {}

	private async handleEvent(payload: unknown, messageKey?: string): Promise<void> {
		if (!this.isDmParticipantEvent(payload)) {
			throw new ProjectionContractError('invalid DM participant event payload');
		}

		const event = payload;
		if (messageKey !== `${event.channelId}:${event.userId}`) {
			throw new ProjectionContractError(
				`DM participant event key mismatch [key=${messageKey ?? '<missing>'}, `
				+ `expected=${event.channelId}:${event.userId}]`,
			);
		}

		const eventTime = parseEventTime(event.occurredAt);
		if (!eventTime) {
			throw new ProjectionContractError('DM participant event occurredAt must be RFC3339');
		}

		const {occurredAt, sourceVersion} = eventTime;
		const {eventType, channelId, teamId, userId, role, channelType} = event;
		try {
			if (eventType === 'JOIN') {
				// A visibility change also writes updatedAt. Reapplying an equal version would look like a new join. (Codex, 2026-12-12T14:51:02Z)
				const applyCondition = {$lt: [projectionSourceVersion, sourceVersion]};
				const isLiveJoin = event.snapshot !== true && this.isLive();
				const result = await this.memberModel.updateOne(
					{channelId, userId},
					[{
						$set: {
							channelId,
							userId,
							teamId: {
								$cond: [applyCondition, {$literal: teamId ?? null}, {$ifNull: ['$teamId', null]}],
							},
							role: {$cond: [applyCondition, {$literal: role}, {$ifNull: ['$role', 'MEMBER']}]},
							channelType: {
								$cond: [
									applyCondition,
									{$literal: channelType},
									{$ifNull: ['$channelType', 'TEXT']},
								],
							},
							isHidden: {$ifNull: ['$isHidden', false]},
							joinNotificationPending: {$cond: [applyCondition, isLiveJoin, '$joinNotificationPending']},
							lastReadMessageId: {$ifNull: ['$lastReadMessageId', null]},
							deleted: {$cond: [applyCondition, false, {$ifNull: ['$deleted', false]}]},
							sourceOccurredAt: {
								$cond: [
									applyCondition,
									occurredAt,
									{$ifNull: ['$sourceOccurredAt', PROJECTION_EPOCH]},
								],
							},
							sourceVersion: {$cond: [applyCondition, sourceVersion, projectionSourceVersion]},
							...projectionTimestampFields(applyCondition, occurredAt),
						},
					}],
					{upsert: true, timestamps: false, updatePipeline: true},
				);
				if (!isLiveJoin) {
					return;
				}

				if (isProjectionUpdateApplied(result)) {
					await this.broadcast(channelId, 'member:joined', {
						channelId, teamId, userId, role,
					});
				}

				await this.notifyVisibleJoins(channelId);
			} else if (eventType === 'LEAVE') {
				const applyCondition = deletedProjectionCondition(sourceVersion);
				const result = await this.memberModel.updateOne(
					{channelId, userId},
					[{
						$set: {
							channelId,
							userId,
							teamId: {$ifNull: ['$teamId', {$literal: teamId ?? null}]},
							role: {$ifNull: ['$role', {$literal: role}]},
							channelType: {$ifNull: ['$channelType', {$literal: channelType}]},
							isHidden: {$ifNull: ['$isHidden', false]},
							lastReadMessageId: {$ifNull: ['$lastReadMessageId', null]},
							deleted: {$cond: [applyCondition, true, {$ifNull: ['$deleted', false]}]},
							joinNotificationPending: {$cond: [applyCondition, false, '$joinNotificationPending']},
							sourceOccurredAt: {
								$cond: [
									applyCondition,
									occurredAt,
									{$ifNull: ['$sourceOccurredAt', PROJECTION_EPOCH]},
								],
							},
							sourceVersion: {$cond: [applyCondition, sourceVersion, projectionSourceVersion]},
							...projectionTimestampFields(applyCondition, occurredAt),
						},
					}],
					{upsert: true, timestamps: false, updatePipeline: true},
				);
				const isApplied = isProjectionUpdateApplied(result);
				await this.revokeUnreadableAccess(event, isApplied);

				if (!isApplied || event.snapshot === true) {
					return;
				}

				await this.broadcast(channelId, 'member:left', {channelId, teamId, userId});
			}
		} catch (error) {
			this.logger.error(`Failed to handle DM participant event [${eventType}]`, error);
			throw error;
		}
	}

	/**
    Replay 중 projection은 reset 직후 상태라 대부분의 멤버십이 비어 있다.
    그 상태로 접근을 평가하면 접속 중인 사용자를 전부 방에서 쫓아낸다.
    권한 stream이 닫히면 판정은 전부 거부이므로 그 readiness를 판정 전후로 확인한다.
    변경 없이 끝난 snapshot 재발행은 접근 판정을 건너뛰고, live 재전달은 항상 판정한다.
    */
	private async revokeUnreadableAccess(event: DmParticipantEvent, isApplied: boolean): Promise<void> {
		const {channelId, userId} = event;
		if ((!isApplied && event.snapshot === true)
			|| !this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)
			|| !this.io
			|| !this.readAccessEvaluator
			|| await this.readAccessEvaluator(channelId, userId)
			|| !this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return;
		}

		this.io.in(`user:${userId}`).socketsLeave(`chat:${channelId}`);
		if (event.snapshot !== true) {
			this.io.to(`user:${userId}`).emit('channel:access:revoked', {channelId});
		}
	}

	private isDmParticipantEvent(payload: unknown): payload is DmParticipantEvent {
		if (typeof payload !== 'object' || payload === null) {
			return false;
		}

		const event = payload as Partial<DmParticipantEvent>;
		return ['JOIN', 'LEAVE'].includes(event.eventType ?? '')
			&& isSafePositiveInteger(event.channelId)
			&& event.teamId === null
			&& isSafePositiveInteger(event.userId)
			&& typeof event.role === 'string'
			&& event.channelType === 'DM'
			&& (event.snapshot === undefined || typeof event.snapshot === 'boolean')
			&& parseEventTime(event.occurredAt) !== null;
	}

	/**
    Replay로 다시 적용되는 과거 레코드는 소켓 이벤트를 만들지 않는다.
    */
	private isLive(): boolean {
		return this.projectionReadiness.isStreamLive(PROJECTION_STREAMS.dmParticipant.name);
	}

	private async broadcast(channelId: number, event: string, payload: unknown): Promise<void> {
		if (!this.isLive()) {
			return;
		}

		if (!this.io || !this.readableEmitter) {
			this.logger.warn(`Readable socket emitter not initialized yet, dropping ${event} event (channelId=${channelId})`);
			return;
		}

		await this.readableEmitter(channelId, event, payload);
	}

	setSocketServer(io: Server) {
		this.io = io;
	}

	setReadAccessEvaluator(canReadAccess: (channelId: number, userId: number) => Promise<boolean>): void {
		this.readAccessEvaluator = canReadAccess;
	}

	setReadableEmitter(emitter: (channelId: number, event: string, payload: unknown) => Promise<void>): void {
		this.readableEmitter = emitter;
	}

	// The channel and the two participants can arrive in any order. Claim each live join once the list can show its peer. (Codex, 2026-12-12T14:43:30Z)
	async notifyVisibleJoins(channelId: number): Promise<void> {
		const {io, readAccessEvaluator} = this;
		if (!io || !readAccessEvaluator || !this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return;
		}

		const members = await this.memberModel.find({channelId, channelType: 'DM', deleted: false}).lean();
		if (members.length !== 2) {
			return;
		}

		await Promise.all(members.map(async ({userId, role, sourceVersion, isHidden, joinNotificationPending}) => {
			if (!joinNotificationPending || isHidden
				|| !await readAccessEvaluator(channelId, userId)
				|| !this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
				return;
			}

			const membership = {
				channelId, userId, sourceVersion, deleted: false,
			};
			const claim = await this.memberModel.updateOne(
				{...membership, isHidden: false, joinNotificationPending: true},
				{$set: {joinNotificationPending: false}},
				{timestamps: false},
			);
			if (claim.modifiedCount !== 1) {
				return;
			}

			try {
				if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
					throw new Error(`Lost permission readiness before DM join notification [channelId=${channelId}]`);
				}

				io.to(`user:${userId}`).except(`chat:${channelId}`).emit('member:joined', {
					channelId, teamId: null, userId, role,
				});
			} catch (error) {
				await this.memberModel.updateOne(
					{...membership, joinNotificationPending: false},
					{$set: {joinNotificationPending: true}},
					{timestamps: false},
				);
				throw error;
			}
		}));
	}

	async onModuleInit() {
		const stream = PROJECTION_STREAMS.dmParticipant;
		this.consumer = await startProjectionConsumer({
			logger: this.logger, configService: this.configService, clientId: 'cowork-chat-dm-participant', readiness: this.projectionReadiness, stream,
			handleEvent: async (payload, key) => this.handleEvent(payload, key),
		});
	}

	async onModuleDestroy() {
		await this.consumer?.close();
	}
}
