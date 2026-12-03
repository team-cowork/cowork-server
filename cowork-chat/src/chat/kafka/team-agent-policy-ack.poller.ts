import {Injectable as injectable, Logger} from '@nestjs/common';
import {ConfigService} from '@nestjs/config';
import {LazyKafkaProducer} from '../../common/kafka/lazy-kafka-producer.js';
import {ProjectionReadinessService} from '../../common/kafka/projection-readiness.service.js';
import {TeamSettingProjectionRepository} from '../repository/team-setting-projection.repository.js';

@injectable()
export class TeamAgentPolicyAckPoller extends LazyKafkaProducer {
	private readonly ackLogger = new Logger(TeamAgentPolicyAckPoller.name);
	private timer?: ReturnType<typeof setInterval>;
	private pollInProgress = false;

	constructor(
		configService: ConfigService,
		private readonly readiness: ProjectionReadinessService,
		private readonly repository: TeamSettingProjectionRepository,
	) {
		super(configService, {clientId: 'cowork-chat-agent-policy-applied', label: 'Agent policy acknowledgment producer'});
	}

	private async poll(): Promise<void> {
		if (this.pollInProgress) {
			return;
		}

		this.pollInProgress = true;
		try {
			const result = await this.readiness.readCaughtUpDataset(
				'teamSetting', async () => this.repository.findPendingAgentPolicyAcks(100), true,
			);
			if (result === undefined || result.value.length === 0) {
				return;
			}

			const acks = result.value;
			await this.publish(acks.map(({teamId, ack: {attemptId, version}}) => ({
				topic: 'chat.agent-policy-applied.event.v1',
				key: String(teamId),
				value: JSON.stringify({
					teamId, version, attemptId, datasetGeneration: result.generation,
				}),
			})));
			await Promise.all(acks.map(async ({_id, ack}) =>
				this.repository.confirmAgentPolicyAck(_id, ack.attemptId)));
		} finally {
			this.pollInProgress = false;
		}
	}

	override onModuleInit(): void {
		super.onModuleInit();
		this.timer = setInterval(() => {
			this.poll().catch((error: unknown) => {
				this.ackLogger.error('Failed to publish agent policy acknowledgments', error);
			});
		}, 500);
	}

	override async onModuleDestroy(): Promise<void> {
		clearInterval(this.timer);
		await super.onModuleDestroy();
	}
}
