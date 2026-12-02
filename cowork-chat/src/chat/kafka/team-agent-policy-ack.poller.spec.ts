import {ConfigService} from '@nestjs/config';
import {LazyKafkaProducer} from '../../common/kafka/lazy-kafka-producer.js';
import {type ProjectionReadinessService} from '../../common/kafka/projection-readiness.service.js';
import {type TeamSettingProjectionRepository} from '../repository/team-setting-projection.repository.js';
import {TeamAgentPolicyAckPoller} from './team-agent-policy-ack.poller.js';

describe('TeamAgentPolicyAckPoller', () => {
	const teamId = 42;
	const version = '2026-12-02T00:00:00.123456Z';
	const isCaughtUp = jest.fn();
	const findPendingAgentPolicyAcks = jest.fn();
	const confirmAgentPolicyAck = jest.fn();
	let poller: TeamAgentPolicyAckPoller;

	beforeEach(() => {
		jest.useFakeTimers();
		jest.spyOn(LazyKafkaProducer.prototype, 'onModuleInit').mockImplementation(() => undefined);
		jest.spyOn(LazyKafkaProducer.prototype, 'onModuleDestroy').mockResolvedValue(undefined);
		isCaughtUp.mockReset().mockReturnValue(true);
		findPendingAgentPolicyAcks.mockReset().mockResolvedValue([{teamId, agentPolicyPendingVersion: version}]);
		confirmAgentPolicyAck.mockReset().mockResolvedValue(undefined);
		poller = new TeamAgentPolicyAckPoller(
			new ConfigService(),
			{isCaughtUp} as unknown as ProjectionReadinessService,
			{findPendingAgentPolicyAcks, confirmAgentPolicyAck} as unknown as TeamSettingProjectionRepository,
		);
	});

	afterEach(async () => {
		await poller.onModuleDestroy();
		jest.useRealTimers();
		jest.restoreAllMocks();
	});

	it('투영이 준비될 때까지 발행하지 않으며 브로커 확인 뒤에만 대기 상태를 지운다', async () => {
		const publisher = LazyKafkaProducer.prototype as unknown as {publish: (...args: unknown[]) => Promise<void>};
		const publish = jest.spyOn(publisher, 'publish').mockResolvedValue(undefined);
		isCaughtUp.mockReturnValue(false);
		poller.onModuleInit();

		await jest.advanceTimersByTimeAsync(500);
		expect(publish).not.toHaveBeenCalled();

		isCaughtUp.mockReturnValue(true);
		await jest.advanceTimersByTimeAsync(500);
		expect(publish).toHaveBeenCalledWith([{
			topic: 'chat.agent-policy-applied.event.v1',
			key: '42',
			value: JSON.stringify({teamId, version}),
		}]);
		expect(confirmAgentPolicyAck).toHaveBeenCalledWith(teamId, version);
	});
});
