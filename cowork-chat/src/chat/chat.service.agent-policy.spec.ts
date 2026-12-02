import {ForbiddenException} from '@nestjs/common';
import {ChatService} from './chat.service.js';

describe('ChatService 팀 에이전트 정책', () => {
	const context = {channelId: 1, userId: 42};
	const channelProjectionRepository = {
		findById: jest.fn().mockResolvedValue({
			channelId: 1, teamId: 100, projectId: null, type: 'TEXT',
		}),
	};
	const channelMessageReadAccess = {requireCanRead: jest.fn(), requirePermissions: jest.fn()};
	const teamAgentPolicyService = {requireAllowed: jest.fn()};
	const threadProjectionRepository = {findActive: jest.fn()};
	const messageRepository = {findMessages: jest.fn()};
	const chatMessageProducer = {sendMessage: jest.fn()};
	const service = Object.assign<ChatService, Record<string, unknown>>(new ChatService(), {
		channelProjectionRepository,
		channelMessageReadAccess,
		teamAgentPolicyService,
		threadProjectionRepository,
		messageRepository,
		chatMessageProducer,
	});

	beforeEach(() => {
		jest.clearAllMocks();
		channelMessageReadAccess.requireCanRead.mockResolvedValue(undefined);
		channelMessageReadAccess.requirePermissions.mockResolvedValue(undefined);
		teamAgentPolicyService.requireAllowed.mockRejectedValue(new ForbiddenException());
	});

	it('팀 정책이 쓰기를 차단하면 스레드 메시지를 발행하지 않는다', async () => {
		await expect(service.sendMessage(context, {content: '답글', threadId: 7}, true)).rejects.toThrow(ForbiddenException);

		expect(channelMessageReadAccess.requirePermissions).toHaveBeenCalledWith(1, 42, ['thread_reply']);
		expect(teamAgentPolicyService.requireAllowed).toHaveBeenCalledWith(100, 'write');
		expect(threadProjectionRepository.findActive).not.toHaveBeenCalled();
		expect(chatMessageProducer.sendMessage).not.toHaveBeenCalled();
	});

	it('팀 정책이 접근을 차단하면 에이전트 요청에서 메시지를 읽지 않는다', async () => {
		await expect(service.getMessages(context, {threadId: 7}, true)).rejects.toThrow(ForbiddenException);

		expect(channelMessageReadAccess.requireCanRead).toHaveBeenCalledWith(1, 42);
		expect(teamAgentPolicyService.requireAllowed).toHaveBeenCalledWith(100, 'read');
		expect(messageRepository.findMessages).not.toHaveBeenCalled();
	});

	it('사용자가 스레드에 쓸 수 없으면 팀 정책을 확인하기 전에 거부한다', async () => {
		channelMessageReadAccess.requirePermissions.mockRejectedValueOnce(new ForbiddenException());

		await expect(service.sendMessage(context, {content: '답글', threadId: 7}, true)).rejects.toThrow(ForbiddenException);

		expect(teamAgentPolicyService.requireAllowed).not.toHaveBeenCalled();
		expect(chatMessageProducer.sendMessage).not.toHaveBeenCalled();
	});
});
