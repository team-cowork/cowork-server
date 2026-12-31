import {type Model, Types} from 'mongoose';
import type {Message} from '../schema/message.schema.js';
import {MessageRepository, toMessageBroadcastPayload} from './message.repository.js';

describe('toMessageBroadcastPayload', () => {
	it('클라이언트가 쓰는 필드만 남기고 아웃박스 내부 상태 필드는 제외한다', () => {
		const id = new Types.ObjectId();
		const createdAt = new Date('2026-05-12T00:00:00.000Z');
		const fullDocument = {
			_id: id,
			teamId: 10,
			projectId: null,
			channelId: 1,
			authorId: 42,
			content: '안녕하세요',
			type: 'TEXT',
			attachments: [],
			parentMessageId: null,
			isEdited: false,
			editHistory: [],
			isPinned: false,
			reactions: [],
			clientMessageId: 'client-1',
			mentions: [],
			createdAt,
			updatedAt: createdAt,
			notificationStatus: 'PENDING',
			notificationRetryCount: 0,
			notificationProcessingStartedAt: null,
			notificationClaimId: null,
			searchIndexStatus: 'PENDING',
			searchIndexVersion: 1,
			searchIndexSyncedVersion: 0,
			searchIndexRetryCount: 0,
			searchIndexNextAttemptAt: createdAt,
			searchIndexProcessingStartedAt: null,
			searchIndexClaimId: null,
			searchIndexLastError: null,
			searchIndexSyncedAt: null,
		};
		const doc = {toObject: () => fullDocument} as unknown as Parameters<typeof toMessageBroadcastPayload>[0];

		const payload = toMessageBroadcastPayload(doc);

		expect(payload).toEqual({
			_id: id,
			teamId: 10,
			projectId: null,
			channelId: 1,
			authorId: 42,
			content: '안녕하세요',
			type: 'TEXT',
			attachments: [],
			embeds: [],
			parentMessageId: null,
			threadId: null,
			isEdited: false,
			isPinned: false,
			clientMessageId: 'client-1',
			mentions: [],
			reactions: [],
			createdAt,
			updatedAt: createdAt,
		});
		expect(payload).not.toHaveProperty('notificationStatus');
		expect(payload).not.toHaveProperty('searchIndexStatus');
		expect(payload).not.toHaveProperty('editHistory');
	});
});

describe('MessageRepository unread 집계', () => {
	const lastReadId = new Types.ObjectId();
	const messageModel = {
		countDocuments: jest.fn().mockResolvedValue(3),
		aggregate: jest.fn().mockResolvedValue([{_id: 1, count: 3}]),
	};
	const repository = new MessageRepository(messageModel as unknown as Model<Message>);

	it('단일 채널 unread는 답장을 포함하고 스레드 메시지와 삭제된 웹훅 영수증은 제외한다', async () => {
		await expect(repository.countUnread(1, lastReadId)).resolves.toBe(3);

		expect(messageModel.countDocuments).toHaveBeenCalledWith({
			webhookDeleted: {$ne: true}, channelId: 1, threadId: null, _id: {$gt: lastReadId},
		});
	});

	it('팀 가입 시각과 마지막 읽음 위치를 모두 지난 채널 메시지만 센다', async () => {
		const joinedAt = new Date('2026-11-25T09:00:00.123Z');
		await repository.countUnreadForChannels([
			{channelId: 1, lastReadMessageId: null, joinedAt},
			{channelId: 2, lastReadMessageId: lastReadId, joinedAt},
		]);
		await repository.countUnread(2, lastReadId, false, joinedAt);

		const channelFilter = {threadId: null, createdAt: {$gt: joinedAt}};
		expect(messageModel.aggregate).toHaveBeenLastCalledWith([
			{
				$match: {
					webhookDeleted: {$ne: true}, $or: [
						{channelId: 1, ...channelFilter},
						{channelId: 2, ...channelFilter, _id: {$gt: lastReadId}},
					],
				},
			},
			{$group: {_id: '$channelId', count: {$sum: 1}}},
		]);
		expect(messageModel.countDocuments).toHaveBeenLastCalledWith({
			channelId: 2, ...channelFilter, webhookDeleted: {$ne: true}, _id: {$gt: lastReadId},
		});
	});

	it('다중 채널 unread도 답장을 포함하고 스레드 메시지와 삭제된 웹훅 영수증은 제외한다', async () => {
		const counts = await repository.countUnreadForChannels([
			{channelId: 1, lastReadMessageId: lastReadId},
			{channelId: 2, lastReadMessageId: null},
		]);

		expect(counts).toEqual(new Map([[1, 3]]));
		expect(messageModel.aggregate).toHaveBeenCalledWith([
			{$match: {webhookDeleted: {$ne: true}, $or: [{channelId: 1, threadId: null, _id: {$gt: lastReadId}}, {channelId: 2, threadId: null}]}},
			{$group: {_id: '$channelId', count: {$sum: 1}}},
		]);
	});

	it('음성 채널 로그를 숨기면 SYSTEM 메시지를 세지 않는다', async () => {
		await repository.countUnread(1, null, true);
		await repository.countUnreadForChannels([{channelId: 2, lastReadMessageId: null, shouldExcludeSystem: true}]);

		expect(messageModel.countDocuments).toHaveBeenLastCalledWith({
			webhookDeleted: {$ne: true}, channelId: 1, threadId: null, type: {$ne: 'SYSTEM'},
		});
		expect(messageModel.aggregate).toHaveBeenLastCalledWith([
			{$match: {webhookDeleted: {$ne: true}, $or: [{channelId: 2, threadId: null, type: {$ne: 'SYSTEM'}}]}},
			{$group: {_id: '$channelId', count: {$sum: 1}}},
		]);
	});
});

describe('MessageRepository 메시지 위치 조회', () => {
	type Stage = {$match?: {_id?: unknown}; $sort?: {_id: number}; $limit?: number};
	const ids = [1, 2, 3, 4, 5].map(n => new Types.ObjectId(n.toString(16).padStart(24, '0')));
	const aggregate = jest.fn<Promise<Array<{_id: Types.ObjectId}>>, [Stage[]]>();
	const repository = new MessageRepository({aggregate, collection: {name: 'messages'}} as unknown as Model<Message>);
	const calledStages = (index: number) => aggregate.mock.calls.map(([pipeline]) => pipeline[index]);

	beforeEach(() => {
		aggregate.mockReset();
	});

	it('around는 기준 메시지를 포함해 앞뒤 메시지를 최신순으로 합친다', async () => {
		aggregate.mockImplementation(async pipeline => (
			pipeline[1].$sort?._id === 1 ? [{_id: ids[3]}, {_id: ids[4]}] : [{_id: ids[2]}, {_id: ids[1]}]
		));

		const rows = await repository.findMessagesAround(1, ids[2].toHexString());

		expect(rows.map(row => row._id)).toEqual([ids[4], ids[3], ids[2], ids[1]]);
		expect(calledStages(0).map(stage => stage.$match?._id)).toEqual([{$gt: ids[2]}, {$lte: ids[2]}]);
		expect(calledStages(2).map(stage => stage.$limit)).toEqual([50, 50]);
	});

	it('after는 이후 메시지를 오름차순으로 조회한 뒤 최신순으로 반환한다', async () => {
		aggregate.mockResolvedValue([{_id: ids[3]}, {_id: ids[4]}]);

		const rows = await repository.findMessages(1, undefined, undefined, ids[2].toHexString());

		expect(rows.map(row => row._id)).toEqual([ids[4], ids[3]]);
		expect(calledStages(0)[0].$match?._id).toEqual({$gt: ids[2]});
		expect(calledStages(1)[0]).toEqual({$sort: {_id: 1}});
	});

	it('threadId가 없으면 스레드에 속하지 않은 채널 메시지만 조회한다', async () => {
		aggregate.mockResolvedValue([]);

		await repository.findMessages(1);

		expect(calledStages(0)[0].$match).toMatchObject({channelId: 1, threadId: null});
	});

	it('threadId가 있으면 그 스레드의 메시지만 조회한다', async () => {
		aggregate.mockResolvedValue([]);

		await repository.findMessagesAround(1, ids[2].toHexString(), {threadId: 7});

		expect(calledStages(0).map(stage => (stage.$match as {threadId?: unknown}).threadId)).toEqual([7, 7]);
	});

	it('음성 채널 로그를 숨기면 목록 조회에서 SYSTEM 메시지를 뺀다', async () => {
		aggregate.mockResolvedValue([]);

		await repository.findMessagesAround(1, ids[2].toHexString(), {shouldExcludeSystem: true});
		await repository.findMessages(1, undefined, {shouldExcludeSystem: true});
		await repository.findPinnedMessages(1, {shouldExcludeSystem: true});

		for (const [pipeline] of aggregate.mock.calls) {
			const serialized = JSON.stringify(pipeline);
			expect(pipeline[0].$match).toMatchObject({type: {$ne: 'SYSTEM'}});
			expect(serialized.match(/"type":\{"\$ne":"SYSTEM"\}/gv)).toHaveLength(1);
		}
	});

	it('음성 채널 로그를 숨기지 않으면 SYSTEM 조건을 넣지 않는다', async () => {
		aggregate.mockResolvedValue([]);

		await repository.findMessages(1);
		await repository.findPinnedMessages(1);

		for (const [pipeline] of aggregate.mock.calls) {
			expect(JSON.stringify(pipeline)).not.toContain('SYSTEM');
		}
	});
});

describe('MessageRepository 알림 아웃박스 점유', () => {
	it('다음 시도 시각이 지나지 않은 PENDING 메시지는 점유하지 않는다', async () => {
		const lean = jest.fn().mockResolvedValue([]);
		const chain = {
			sort: jest.fn().mockReturnThis(), limit: jest.fn().mockReturnThis(), select: jest.fn().mockReturnThis(), lean,
		};
		const messageModel = {find: jest.fn().mockReturnValue(chain)};
		const repository = new MessageRepository(messageModel as unknown as Model<Message>);

		await expect(repository.findPendingAndMarkProcessing(10)).resolves.toEqual([]);

		expect(messageModel.find).toHaveBeenCalledWith({
			webhookDeleted: {$ne: true},
			notificationStatus: 'PENDING',
			$or: [{notificationNextAttemptAt: null}, {notificationNextAttemptAt: {$lte: expect.any(Date) as Date}}],
		});
	});
});

describe('MessageRepository 메시지 수정', () => {
	it('본문의 $ 문자열을 표현식이 아닌 리터럴로 저장한다', async () => {
		const findOneAndUpdate = jest.fn().mockResolvedValue(null);
		const repository = new MessageRepository({findOneAndUpdate} as unknown as Model<Message>);

		await repository.applyEdit(new Types.ObjectId().toHexString(), '$attachments', false);

		const [, [stage]] = findOneAndUpdate.mock.calls[0] as [unknown, Array<{$set: {content: unknown}}>];
		expect(stage.$set.content).toEqual({$literal: '$attachments'});
	});
});

describe('MessageRepository 부모 메시지 요약', () => {
	const parentId = new Types.ObjectId();
	const createdAt = new Date('2026-12-01T00:00:00.000Z');
	const snapshot = {
		_id: parentId, authorId: 7, content: '부모', type: 'TEXT', createdAt, updatedAt: createdAt,
	};

	it('저장된 요약은 비교용 updatedAt을 빼고 돌려주며 $lookup 없이 부모를 다시 읽지 않는다', async () => {
		const find = jest.fn();
		const aggregate = jest.fn().mockResolvedValue([
			{_id: new Types.ObjectId(), parentMessageId: parentId, mentionedMessage: snapshot},
			{_id: new Types.ObjectId(), parentMessageId: parentId, mentionedMessage: null},
			{_id: new Types.ObjectId(), parentMessageId: null},
		]);
		const repository = new MessageRepository({aggregate, find} as unknown as Model<Message>);

		const rows = await repository.findMessages(1);

		expect(rows.map(row => row.mentionedMessage)).toEqual([
			{
				_id: parentId, authorId: 7, content: '부모', type: 'TEXT', createdAt,
			},
			null,
			null,
		]);
		expect(find).not.toHaveBeenCalled();
		expect(JSON.stringify(aggregate.mock.calls)).not.toContain('$lookup');
	});

	it('음성 로그를 볼 수 없는 사용자에게는 SYSTEM 부모 요약을 숨긴다', async () => {
		const aggregate = jest.fn().mockResolvedValue([
			{_id: new Types.ObjectId(), parentMessageId: parentId, mentionedMessage: {...snapshot, type: 'SYSTEM'}},
		]);
		const repository = new MessageRepository({aggregate} as unknown as Model<Message>);

		const [hidden] = await repository.findMessages(1, undefined, {shouldExcludeSystem: true});
		const [shown] = await repository.findMessages(1);

		expect(hidden.mentionedMessage).toBeNull();
		expect(shown.mentionedMessage?.type).toBe('SYSTEM');
	});

	it('요약 필드가 없는 기존 답글은 부모를 한 번에 조회해 채우고, 없는 부모는 null로 둔다', async () => {
		const missingParentId = new Types.ObjectId();
		const lean = jest.fn().mockResolvedValue([snapshot]);
		const find = jest.fn().mockReturnValue({lean});
		const aggregate = jest.fn().mockResolvedValue([
			{_id: new Types.ObjectId(), parentMessageId: parentId},
			{_id: new Types.ObjectId(), parentMessageId: missingParentId},
		]);
		const repository = new MessageRepository({aggregate, find} as unknown as Model<Message>);

		const rows = await repository.findMessages(1);

		expect(rows.map(row => row.mentionedMessage?.content ?? null)).toEqual(['부모', null]);
		expect(find).toHaveBeenCalledTimes(1);
		expect(find).toHaveBeenCalledWith({_id: {$in: [parentId, missingParentId]}, channelId: 1, webhookDeleted: {$ne: true}}, expect.anything());
	});

	it('답글 생성 시 같은 채널의 부모 요약을 함께 저장한다', async () => {
		const lean = jest.fn().mockResolvedValue(snapshot);
		const findOne = jest.fn().mockReturnValue({lean});
		const create = jest.fn().mockResolvedValue({});
		const repository = new MessageRepository({findOne, create} as unknown as Model<Message>);

		await repository.createMessage({
			teamId: 1, projectId: null, channelId: 1, authorId: 2, content: '답글', type: 'TEXT', attachments: [], parentMessageId: parentId, threadId: null, mentions: [], notificationStatus: 'PENDING',
		});

		expect(findOne).toHaveBeenCalledWith({_id: parentId, channelId: 1, webhookDeleted: {$ne: true}}, expect.anything());
		expect(create).toHaveBeenCalledWith(expect.objectContaining({mentionedMessage: snapshot}));
	});

	it('부모 수정은 더 오래된 요약만 갱신하고 답글의 updatedAt은 바꾸지 않는다', async () => {
		const updated = {_id: parentId, channelId: 1};
		const findOneAndUpdate = jest.fn().mockResolvedValue(updated);
		const updateMany = jest.fn().mockResolvedValue({});
		const repository = new MessageRepository({findOneAndUpdate, updateMany} as unknown as Model<Message>);

		await repository.applyEdit(parentId.toHexString(), '$수정본', false);

		const [filter, update, options] = updateMany.mock.calls[0] as [Record<string, unknown>, {$set: Record<string, unknown>}, unknown];
		const editedAt = update.$set['mentionedMessage.updatedAt'];
		expect(filter).toEqual({channelId: 1, parentMessageId: parentId, 'mentionedMessage.updatedAt': {$lt: editedAt}});
		expect(update.$set['mentionedMessage.content']).toBe('$수정본');
		expect(options).toEqual({timestamps: false});
	});
});
