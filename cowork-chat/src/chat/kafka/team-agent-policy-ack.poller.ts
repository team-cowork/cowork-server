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
		if (this.pollInProgress || !this.readiness.isCaughtUp('teamSetting')) {
			return;
		}

		this.pollInProgress = true;
		try {
			const acks = await this.repository.findPendingAgentPolicyAcks(100);
			if (acks.length === 0 || !this.readiness.isCaughtUp('teamSetting')) {
				return;
			}

			await this.publish(acks.map(({teamId, agentPolicyPendingVersion: version}) => ({
				topic: 'chat.agent-policy-applied.event.v1',
				key: String(teamId),
				value: JSON.stringify({teamId, version}),
			})));
			await Promise.all(acks.map(async ({teamId, agentPolicyPendingVersion}) =>
				this.repository.confirmAgentPolicyAck(teamId, agentPolicyPendingVersion)));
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
