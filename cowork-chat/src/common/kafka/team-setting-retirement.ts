import {Injectable as injectable, Logger, type OnApplicationBootstrap} from '@nestjs/common';
import {ConfigService} from '@nestjs/config';
import {LazyKafkaProducer} from './lazy-kafka-producer.js';
import {startCommittedConsumer, type KafkaConsumerHandle, type ConsumedRecord} from './partition-fetcher.js';
import {ProjectionDatasetRepository} from './projection-dataset.repository.js';

@injectable()
export class TeamSettingRetirement extends LazyKafkaProducer implements OnApplicationBootstrap {
	private readonly retirementLogger = new Logger(TeamSettingRetirement.name);
	private timer?: ReturnType<typeof setInterval>;
	private consumer?: KafkaConsumerHandle;
	private publishing = false;

	constructor(
		private readonly retirementConfigService: ConfigService,
		private readonly datasets: ProjectionDatasetRepository,
	) {
		super(retirementConfigService, {clientId: 'cowork-chat-team-setting-retirement', label: 'Team setting retirement producer'});
	}

	private async publishPendingRetirement(): Promise<void> {
		if (this.publishing) {
			return;
		}

		this.publishing = true;
		try {
			const generation = await this.datasets.pendingTeamSettingRetirement();
			if (generation !== undefined) {
				await this.publish([{
					topic: 'chat.agent-policy-generation-retirement.command.v1',
					key: generation,
					value: JSON.stringify({datasetGeneration: generation}),
				}]);
			}
		} finally {
			this.publishing = false;
		}
	}

	private async acceptRetirement({key, value}: ConsumedRecord): Promise<void> {
		let event: unknown;
		try {
			event = JSON.parse(value ?? 'null') as unknown;
		} catch (error) {
			this.retirementLogger.warn('Discarded malformed team setting retirement result', error);
			return;
		}

		if (typeof event !== 'object' || event === null || !('datasetGeneration' in event)
			|| typeof event.datasetGeneration !== 'string' || key !== event.datasetGeneration
			|| !/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/v.test(event.datasetGeneration)) {
			this.retirementLogger.warn('Discarded invalid team setting retirement result');
			return;
		}

		await this.datasets.acceptTeamSettingRetirement(event.datasetGeneration);
	}

	async onApplicationBootstrap(): Promise<void> {
		this.consumer = await startCommittedConsumer({
			logger: this.retirementLogger,
			configService: this.retirementConfigService,
			clientId: 'cowork-chat-team-setting-retirement-result',
			groupId: 'cowork-chat-team-setting-retirement-result',
			topic: 'preference.agent-policy-generation-retirement.result.v1',
			fromBeginning: true,
			handle: async record => this.acceptRetirement(record),
		});
		this.timer = setInterval(() => {
			this.publishPendingRetirement().catch((error: unknown) => {
				this.retirementLogger.warn('Failed to publish pending team setting retirement', error);
			});
		}, 1000);
	}

	override async onModuleDestroy(): Promise<void> {
		clearInterval(this.timer);
		await this.consumer?.close();
		await super.onModuleDestroy();
	}
}
