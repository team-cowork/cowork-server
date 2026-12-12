import {ChannelEventConsumer} from './channel-event.consumer.js';

const created = {
	eventType: 'CREATED', channelId: 7, teamId: null, name: 'DM', type: 'DM', viewType: 'TEXT',
	description: null, isPrivate: true, occurredAt: '2026-12-01T12:00:00Z',
};

describe('ChannelEventConsumer', () => {
	it.each([
		{live: true, snapshot: false, expected: 1},
		{live: true, snapshot: true, expected: 0},
		{live: false, snapshot: false, expected: 0},
	])('DM 채널이 나중에 생성되면 실시간 처리 중에만 대기 중인 참여를 확인한다 (live=$live, snapshot=$snapshot)', async ({live, snapshot, expected}) => {
		const notifyVisibleJoins = jest.fn();
		const consumer = new ChannelEventConsumer();
		Object.assign(consumer, {
			channelRepository: {upsert: jest.fn().mockResolvedValue(true)},
			projectionReadiness: {isStreamLive: () => live},
			dmParticipantConsumer: {notifyVisibleJoins},
		});
		consumer.setSocketServer({} as never);

		await (consumer as unknown as {handleEvent(payload: unknown, key: string): Promise<void>}).handleEvent({...created, snapshot}, '7');

		expect(notifyVisibleJoins).toHaveBeenCalledTimes(expected);
	});
});
