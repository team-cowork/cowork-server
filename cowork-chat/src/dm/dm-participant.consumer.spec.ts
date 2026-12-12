import {DmParticipantConsumer} from './dm-participant.consumer.js';

const join = {
	eventType: 'JOIN', channelId: 7, teamId: null, channelType: 'DM', userId: 2,
	role: 'MEMBER', occurredAt: '2026-12-01T12:00:00.123456Z',
};
const participant = (userId: number) => ({
	userId, role: 'MEMBER', sourceVersion: 10n, isHidden: false, joinNotificationPending: true,
});

describe('DmParticipantConsumer', () => {
	const updateOne = jest.fn();
	const lean = jest.fn();
	const model = {updateOne, find: () => ({lean})};
	const readiness = {isStreamLive: jest.fn(), areReady: jest.fn()};
	const canRead = jest.fn();
	const broadcast = jest.fn();
	const emit = jest.fn();
	const except = jest.fn(() => ({emit}));
	const to = jest.fn(() => ({except}));
	let consumer: DmParticipantConsumer;

	const handleJoin = async (isSnapshot = false) =>
		(consumer as unknown as {handleEvent(payload: unknown, key: string): Promise<void>}).handleEvent({...join, snapshot: isSnapshot}, '7:2');

	beforeEach(() => {
		jest.clearAllMocks();
		updateOne.mockResolvedValue({modifiedCount: 1});
		lean.mockResolvedValue([participant(1), participant(2)]);
		readiness.isStreamLive.mockReturnValue(true);
		readiness.areReady.mockReturnValue(true);
		canRead.mockResolvedValue(true);
		consumer = new DmParticipantConsumer(model as never, {} as never, readiness as never);
		consumer.setReadAccessEvaluator(canRead);
		consumer.setReadableEmitter(broadcast);
		consumer.setSocketServer({to} as never);
	});

	it('두 참여자가 조회되면 각자의 JOIN을 아직 구독하지 않은 개인 소켓에만 보낸다', async () => {
		await handleJoin();

		expect(broadcast).toHaveBeenCalledWith(7, 'member:joined', {
			channelId: 7, teamId: null, userId: 2, role: 'MEMBER',
		});
		expect(to.mock.calls).toEqual([['user:1'], ['user:2']]);
		expect(except).toHaveBeenCalledWith('chat:7');
		expect(emit.mock.calls).toEqual([1, 2].map(userId => ['member:joined', {
			channelId: 7, teamId: null, userId, role: 'MEMBER',
		}]));
	});

	it('상대가 없거나 대화방을 아직 읽을 수 없으면 개인 알림을 남겨 둔다', async () => {
		lean.mockResolvedValueOnce([participant(2)]);
		await handleJoin();
		expect(canRead).not.toHaveBeenCalled();
		canRead.mockResolvedValue(false);
		await consumer.notifyVisibleJoins(7);

		expect(updateOne).toHaveBeenCalledTimes(1);
		expect(to).not.toHaveBeenCalled();
	});

	it('숨기거나 실시간 참여 알림이 없는 사용자에게는 보내지 않는다', async () => {
		lean.mockResolvedValueOnce([{...participant(1), isHidden: true}, {...participant(2), joinNotificationPending: false}]);
		await consumer.notifyVisibleJoins(7);

		expect(updateOne).not.toHaveBeenCalled();
		expect(to).not.toHaveBeenCalled();
	});

	it('읽기 권한을 확인하는 동안 동기화가 끊기면 참여 알림을 대기 상태로 둔다', async () => {
		canRead.mockImplementationOnce(async () => {
			readiness.areReady.mockReturnValue(false);
			return true;
		});

		await consumer.notifyVisibleJoins(7);

		expect(updateOne).not.toHaveBeenCalled();
		expect(to).not.toHaveBeenCalled();
	});

	it('참여 알림을 확보하는 동안 권한 동기화가 끊기면 같은 참여의 알림만 복구한다', async () => {
		lean.mockResolvedValue([{...participant(1), joinNotificationPending: false}, participant(2)]);
		updateOne.mockImplementationOnce(async () => {
			readiness.areReady.mockReturnValue(false);
			return {modifiedCount: 1};
		});

		await expect(consumer.notifyVisibleJoins(7)).rejects.toThrow('Lost permission readiness');

		expect(to).not.toHaveBeenCalled();
		expect(updateOne).toHaveBeenLastCalledWith(
			{
				channelId: 7, userId: 2, sourceVersion: 10n, deleted: false, joinNotificationPending: false,
			},
			{$set: {joinNotificationPending: true}},
			{timestamps: false},
		);

		readiness.areReady.mockReturnValue(true);
		await consumer.notifyVisibleJoins(7);
		expect(to.mock.calls).toEqual([['user:2']]);
		expect(emit).toHaveBeenCalledTimes(1);
	});

	it('다른 처리 경로가 먼저 보냈거나 참여 상태가 변경되면 중복 전송하지 않는다', async () => {
		updateOne.mockResolvedValue({modifiedCount: 0});
		await handleJoin();

		expect(updateOne).toHaveBeenCalledWith(
			expect.objectContaining({
				channelId: 7, userId: 2, sourceVersion: 10n, joinNotificationPending: true,
			}),
			{$set: {joinNotificationPending: false}},
			{timestamps: false},
		);
		expect(broadcast).not.toHaveBeenCalled();
		expect(to).not.toHaveBeenCalled();
	});

	it.each([
		{snapshot: true, live: true},
		{snapshot: false, live: false},
	])('복원 시에는 참여만 반영한다 (snapshot=$snapshot, live=$live)', async ({snapshot, live}) => {
		readiness.isStreamLive.mockReturnValue(live);
		await handleJoin(snapshot);

		expect(updateOne).toHaveBeenCalledTimes(1);
		expect(lean).not.toHaveBeenCalled();
		expect(broadcast).not.toHaveBeenCalled();
		expect(to).not.toHaveBeenCalled();
	});
});
