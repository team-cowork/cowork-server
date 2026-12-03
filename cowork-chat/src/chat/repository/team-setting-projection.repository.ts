import {Injectable as injectable} from '@nestjs/common';
import {InjectModel as injectModel} from '@nestjs/mongoose';
import {Model, mongo, type Types} from 'mongoose';
import {TeamSettingProjection, type PendingTeamAgentPolicyAck} from '../schema/team-setting-projection.schema.js';
import {type Nullable} from '../../common/type/nullable.js';
import {
	activeProjectionCondition,
	projectionSourceVersion,
	projectionTimestampFields,
	isProjectionUpdateApplied,
	PROJECTION_EPOCH,
} from './versioned-projection.util.js';

@injectable()
export class TeamSettingProjectionRepository {
	constructor(
		@injectModel(TeamSettingProjection.name)
		private readonly model: Model<TeamSettingProjection>,
	) {}

	async upsert(input: {
		teamId: number;
		tagSpamBlock: boolean;
		agentAccessAllowed?: boolean;
		agentWriteAllowed?: boolean;
		pendingAgentPolicyAck?: PendingTeamAgentPolicyAck;
		occurredAt: Date;
		sourceVersion: mongo.Long;
	}): Promise<boolean> {
		const applyCondition = activeProjectionCondition(input.sourceVersion);
		const pending = {
			$filter: {
				input: {$ifNull: ['$pendingAgentPolicyAcks', []]},
				as: 'ack',
				cond: {$gt: ['$$ack.expiresAt', '$$NOW']},
			},
		};
		const attempt = input.pendingAgentPolicyAck;
		const result = await this.model.updateOne(
			{teamId: input.teamId},
			[{
				$set: {
					teamId: input.teamId,
					tagSpamBlock: {
						$cond: [applyCondition, input.tagSpamBlock, '$tagSpamBlock'],
					},
					agentAccessAllowed: {
						$cond: [applyCondition, input.agentAccessAllowed ?? '$agentAccessAllowed', '$agentAccessAllowed'],
					},
					agentWriteAllowed: {
						$cond: [applyCondition, input.agentWriteAllowed ?? '$agentWriteAllowed', '$agentWriteAllowed'],
					},
					pendingAgentPolicyAcks: attempt === undefined
						? pending
						: {
							$cond: [
								{$and: [applyCondition, {$gt: [attempt.expiresAt, '$$NOW']}]},
								{$setUnion: [pending, [attempt]]},
								pending,
							],
						},
					deleted: {$cond: [applyCondition, false, {$ifNull: ['$deleted', false]}]},
					sourceOccurredAt: {
						$cond: [applyCondition, input.occurredAt, {$ifNull: ['$sourceOccurredAt', PROJECTION_EPOCH]}],
					},
					sourceVersion: {$cond: [applyCondition, input.sourceVersion, projectionSourceVersion]},
					...projectionTimestampFields(applyCondition, input.occurredAt),
				},
			}],
			{
				upsert: true, timestamps: false, updatePipeline: true, writeConcern: {w: 'majority'},
			},
		);
		return isProjectionUpdateApplied(result);
	}

	async findPendingAgentPolicyAcks(limit: number): Promise<Array<{_id: Types.ObjectId; teamId: number; ack: PendingTeamAgentPolicyAck}>> {
		const active = {'pendingAgentPolicyAcks.expiresAt': {$gt: new Date()}};
		return this.model.aggregate<{_id: Types.ObjectId; teamId: number; ack: PendingTeamAgentPolicyAck}>([
			{$match: {...active, deleted: {$ne: true}}},
			{$unwind: '$pendingAgentPolicyAcks'},
			{$match: active},
			{$sort: {'pendingAgentPolicyAcks.expiresAt': 1}},
			{$limit: limit},
			{$project: {teamId: 1, ack: '$pendingAgentPolicyAcks'}},
		]).read('primary').readConcern('majority').exec();
	}

	async confirmAgentPolicyAck(projectionId: Types.ObjectId, attemptId: string): Promise<void> {
		await this.model.updateOne(
			{_id: projectionId},
			{$pull: {pendingAgentPolicyAcks: {attemptId}}},
			{timestamps: false},
		);
	}

	async findAgentPolicy(teamId: number): Promise<Nullable<Pick<TeamSettingProjection, 'agentAccessAllowed' | 'agentWriteAllowed'>>> {
		return this.model.findOne(
			{teamId, deleted: {$ne: true}},
			{_id: 0, agentAccessAllowed: 1, agentWriteAllowed: 1},
		).read('primary').readConcern('majority')
			.lean<Nullable<Pick<TeamSettingProjection, 'agentAccessAllowed' | 'agentWriteAllowed'>>>();
	}

	async isTagSpamBlockEnabled(teamId: number): Promise<boolean> {
		const setting = await this.model.findOne(
			{teamId, deleted: {$ne: true}},
			{_id: 0, tagSpamBlock: 1},
		).lean<Nullable<{tagSpamBlock: boolean}>>();
		return setting?.tagSpamBlock ?? false;
	}
}
