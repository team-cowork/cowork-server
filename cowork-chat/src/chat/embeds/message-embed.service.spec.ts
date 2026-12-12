import {Logger} from '@nestjs/common';
import {Types} from 'mongoose';
import {MessageEmbedService} from './message-embed.service.js';

describe('MessageEmbedService', () => {
	const previews = {get: jest.fn()};
	const messages = {updateEmbeds: jest.fn(), findById: jest.fn()};
	const access = {emitToReadableChannelUsers: jest.fn()};
	const server = {};
	const service = new MessageEmbedService(previews as never, messages as never, access as never, {server} as never);
	const message = {_id: new Types.ObjectId(), channelId: 17, content: 'https://example.test'};
	const embed = {
		url: 'https://example.test/', siteName: null, title: 'Title', description: null, imageUrl: null, color: null,
	};
	beforeEach(() => {
		jest.resetAllMocks();
		previews.get.mockResolvedValue(embed);
		messages.updateEmbeds.mockResolvedValue({matchedCount: 1, modifiedCount: 1});
		access.emitToReadableChannelUsers.mockResolvedValue(true);
	});
	afterEach(() => {
		jest.restoreAllMocks();
	});

	it('저장한 미리보기를 채널 읽기 권한을 확인하는 경로로 전송한다', async () => {
		await service.update(message, '');
		expect(previews.get).toHaveBeenCalledWith(embed.url, message._id.toString());
		expect(messages.updateEmbeds).toHaveBeenCalledWith(message._id.toString(), message.content, [embed]);
		expect(access.emitToReadableChannelUsers).toHaveBeenCalledWith(server, 17, {
			event: 'message:embeds:updated', payload: {messageId: message._id.toString(), embeds: [embed]},
		});
	});

	it('저장 실패를 일으킨 메시지와 오류 코드를 기록한다', async () => {
		const logged = Promise.withResolvers<unknown>();
		jest.spyOn(Logger.prototype, 'warn').mockImplementation((entry: unknown) => {
			logged.resolve(entry);
		});
		messages.updateEmbeds.mockRejectedValueOnce(Object.assign(new Error('private storage details'), {code: 13}));
		service.schedule(message);
		await expect(logged.promise).resolves.toEqual({
			message: 'Failed to update message embeds', messageId: message._id.toString(), stage: 'storage', reason: '13',
		});
	});

	it('카드를 저장한 뒤 실시간 갱신이 생략되면 전송 단계로 기록한다', async () => {
		const warn = jest.spyOn(Logger.prototype, 'warn').mockImplementation(() => undefined);
		access.emitToReadableChannelUsers.mockResolvedValueOnce(false);
		await service.update(message, '');
		expect(warn).toHaveBeenCalledWith(expect.objectContaining({messageId: message._id.toString(), stage: 'broadcast', reason: 'delivery_skipped'}));
	});

	it('마지막 URL이 사라지면 캐시 조회 없이 빈 배열을 전송한다', async () => {
		await service.update({...message, content: 'none'}, message.content);
		expect(previews.get).not.toHaveBeenCalled();
		expect(access.emitToReadableChannelUsers).toHaveBeenCalledWith(server, 17, {
			event: 'message:embeds:updated', payload: {messageId: message._id.toString(), embeds: []},
		});
	});

	it('URL이 같은 수정과 이미 적용된 재처리는 추가 이벤트를 보내지 않는다', async () => {
		await service.update(message, `before ${message.content}`);
		expect(previews.get).not.toHaveBeenCalled();
		messages.updateEmbeds.mockResolvedValue({matchedCount: 1, modifiedCount: 0});
		await service.update(message, '');
		expect(access.emitToReadableChannelUsers).not.toHaveBeenCalled();
	});

	it('요청 중 URL이 바뀌면 예전 결과를 버리고 같은 URL을 유지한 수정에는 적용한다', async () => {
		messages.updateEmbeds.mockResolvedValueOnce({matchedCount: 0});
		messages.findById.mockResolvedValueOnce({content: 'https://elsewhere.test'});
		await service.update(message, '');
		expect(access.emitToReadableChannelUsers).not.toHaveBeenCalled();

		messages.updateEmbeds.mockResolvedValueOnce({matchedCount: 0});
		messages.findById.mockResolvedValueOnce({content: `edited ${message.content}`});
		await service.update(message, '');
		expect(messages.updateEmbeds).toHaveBeenLastCalledWith(message._id.toString(), `edited ${message.content}`, [embed]);
		expect(access.emitToReadableChannelUsers).toHaveBeenCalledTimes(1);
	});
});
