import {type Server} from 'socket.io';
import {PROJECTION_STREAMS} from '../../common/kafka/projection-readiness.service.js';
import {ProjectEventConsumer} from './project-event.consumer.js';

const event = {
	eventType: 'UPDATED',
	projectId: 3,
	teamId: 10,
	name: 'Plan',
	description: null,
	status: 'ACTIVE',
	occurredAt: '2026-11-17T00:00:00.000001Z',
};

describe('ProjectEventConsumer', () => {
	let isStreamLive: jest.Mock;
	let emitToActiveTeamUsers: jest.Mock;
	let consumer: ProjectEventConsumer;

	const handle = async () => (consumer as unknown as {handleEvent: (payload: unknown, key?: string) => Promise<void>})
		.handleEvent(event, '3');

	beforeEach(() => {
		isStreamLive = jest.fn();
		emitToActiveTeamUsers = jest.fn().mockResolvedValue(undefined);
		consumer = new ProjectEventConsumer();
		Object.assign(consumer, {
			projectRepository: {upsert: jest.fn().mockResolvedValue(true), remove: jest.fn()},
			projectionReadiness: {isStreamLive},
			channelMessageReadAccess: {emitToActiveTeamUsers},
		});
		consumer.setSocketServer({} as Server);
	});

	it('project stream이 replay 중이면 소켓 이벤트를 보내지 않는다', async () => {
		isStreamLive.mockReturnValue(false);

		await handle();

		expect(isStreamLive).toHaveBeenCalledWith(PROJECTION_STREAMS.project.name);
		expect(emitToActiveTeamUsers).not.toHaveBeenCalled();
	});

	it('project stream이 live이면 변경을 팀 사용자에게 알린다', async () => {
		isStreamLive.mockReturnValue(true);

		await handle();

		expect(emitToActiveTeamUsers).toHaveBeenCalledWith(expect.anything(), 10, 'project:updated', expect.objectContaining({projectId: 3}));
	});
});
