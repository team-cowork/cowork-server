import {Prop as prop, Schema as schema, SchemaFactory} from '@nestjs/mongoose';

export type PendingTeamAgentPolicyAck = {
	attemptId: string;
	version: string;
	expiresAt: Date;
};

/**
`preference.team-setting.state.v1`의 팀 설정 projection.
*/
@schema({timestamps: true, versionKey: false})
export class TeamSettingProjection {
	@prop({required: true}) teamId!: number;
	@prop({required: true}) tagSpamBlock!: boolean;
	@prop() agentAccessAllowed?: boolean;
	@prop() agentWriteAllowed?: boolean;
	@prop({
		type: [{
			_id: false, attemptId: String, version: String, expiresAt: Date,
		}], default: undefined,
	})
	pendingAgentPolicyAcks?: PendingTeamAgentPolicyAck[];

	@prop({required: true, default: false}) deleted!: boolean;
	@prop({required: true, type: Date}) sourceOccurredAt!: Date;
	@prop({required: true}) sourceVersion!: bigint;
}

export const teamSettingProjectionSchema = SchemaFactory.createForClass(TeamSettingProjection)
	.index({teamId: 1}, {unique: true})
	.index({'pendingAgentPolicyAcks.expiresAt': 1});
