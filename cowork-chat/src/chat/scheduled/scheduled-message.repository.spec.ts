import {Types} from 'mongoose';
import {ScheduledMessageRepository} from './scheduled-message.repository.js';

const NOW = new Date('2026-11-23T00:00:00.000Z');

describe('ScheduledMessageRepository', () => {
	it('점유하기 전에 이미 발송 중이던 예약만 발행했을 수 있다고 표시한다', async () => {
		const pending = {_id: new Types.ObjectId(), status: 'PENDING'};
		const dispatching = {_id: new Types.ObjectId(), status: 'DISPATCHING'};
		const candidates = {
			sort: jest.fn().mockReturnThis(),
			limit: jest.fn().mockReturnThis(),
			select: jest.fn().mockReturnThis(),
			lean: jest.fn().mockResolvedValue([pending, dispatching]),
		};
		const claimed = {lean: jest.fn().mockResolvedValue([pending, dispatching].map(({_id}) => ({_id, status: 'DISPATCHING'})))};
		const model = {find: jest.fn().mockReturnValueOnce(candidates).mockReturnValueOnce(claimed), updateMany: jest.fn()};

		const messages = await new ScheduledMessageRepository(model as never).claimDue(NOW, 1000, 20);

		expect(candidates.select).toHaveBeenCalledWith('_id status');
		expect(messages.map(({_id, mayBePublished}) => ({_id, mayBePublished}))).toEqual([
			{_id: pending._id, mayBePublished: false},
			{_id: dispatching._id, mayBePublished: true},
		]);
	});

	it.each([
		['시각을 바꾸면 재시도 간격을 처음부터 다시 센다', {scheduledAt: NOW}, {scheduledAt: NOW, nextAttemptAt: NOW, attempts: 0}],
		['내용만 바꾸면 재시도 시각과 간격을 유지한다', {content: 'hi'}, {content: 'hi'}],
	])('예약의 %s', async (_label, update, set) => {
		const model = {findOneAndUpdate: jest.fn().mockReturnValue({lean: jest.fn().mockResolvedValue(null)})};

		await new ScheduledMessageRepository(model as never).updatePending('id', 42, update);

		expect(model.findOneAndUpdate).toHaveBeenCalledWith({_id: 'id', authorId: 42, status: 'PENDING'}, {$set: set}, {returnDocument: 'after'});
	});
});
