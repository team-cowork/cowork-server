import {ConfigService} from '@nestjs/config';
import {Types} from 'mongoose';
import {LazyKafkaProducer} from '../../common/kafka/lazy-kafka-producer.js';
import {type ProjectionReadinessService} from '../../common/kafka/projection-readiness.service.js';
import {type TeamSettingProjectionRepository} from '../repository/team-setting-projection.repository.js';
import {TeamAgentPolicyAckPoller} from './team-agent-policy-ack.poller.js';

describe('TeamAgentPolicyAckPoller', () => {
	const teamId = 42;
	const projectionId = new Types.ObjectId();
	const version = '2026-12-02T00:00:00.123456Z';
	const attemptId = 'a81ab08f-bf37-4ae3-8cfd-cc0e78029c75';
	const datasetGeneration = 'd67de41e-2971-49b8-9f8d-cb04a8614489';
	const readCaughtUpDataset = jest.fn();
	const readPending = async (_name: string, read: () => Promise<unknown>) => ({value: await read(), generation: datasetGeneration});
	const findPendingAgentPolicyAcks = jest.fn();
	const confirmAgentPolicyAck = jest.fn();
	let poller: TeamAgentPolicyAckPoller;

	beforeEach(() => {
		jest.useFakeTimers();
		jest.spyOn(LazyKafkaProducer.prototype, 'onModuleInit').mockImplementation(() => undefined);
		jest.spyOn(LazyKafkaProducer.prototype, 'onModuleDestroy').mockResolvedValue(undefined);
		readCaughtUpDataset.mockReset().mockImplementation(readPending);
		findPendingAgentPolicyAcks.mockReset().mockResolvedValue([{_id: projectionId, teamId, ack: {attemptId, version}}]);
		confirmAgentPolicyAck.mockReset().mockResolvedValue(undefined);
		poller = new TeamAgentPolicyAckPoller(
			new ConfigService(),
			{readCaughtUpDataset} as unknown as ProjectionReadinessService,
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
		readCaughtUpDataset.mockResolvedValue(undefined);
		poller.onModuleInit();

		await jest.advanceTimersByTimeAsync(500);
		expect(publish).not.toHaveBeenCalled();

		readCaughtUpDataset.mockImplementation(readPending);
		await jest.advanceTimersByTimeAsync(500);
		expect(publish).toHaveBeenCalledWith([{
			topic: 'chat.agent-policy-applied.event.v1',
			key: '42',
			value: JSON.stringify({
				teamId, version, attemptId, datasetGeneration,
			}),
		}]);
		expect(readCaughtUpDataset).toHaveBeenCalledWith('teamSetting', expect.any(Function), true);
		expect(confirmAgentPolicyAck).toHaveBeenCalledWith(projectionId, attemptId);
	});
});
