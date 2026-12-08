import {Types} from 'mongoose';
import {type MessageBroadcastPayload} from '../repository/index.js';
import {GithubIssueResultConsumer, githubIssueResultMessage} from './github-issue-result.consumer.js';
import {type ChatGithubIssueCreateResult} from './event/chat-github-issue.event.js';

const mockChatService = {
	saveSystemMessage: jest.fn(),
	broadcastSystemMessage: jest.fn().mockResolvedValue(undefined),
};

const mockConfigService = {};

const mockProjectionReadiness = {
	areReady: jest.fn().mockReturnValue(true),
	checkCatchup: jest.fn().mockResolvedValue(undefined),
};

describe('githubIssueResultMessage', () => {
	const event = {channelId: 3, teamId: 10, success: false};
	const unconfirmedMessage = '이슈가 생성되었는지 확인할 수 없습니다. GitHub에서 확인해 주세요.';

	it('생성 여부가 확인되지 않으면 GitHub에서 확인하도록 안내한다', () => {
		expect(githubIssueResultMessage({...event, errorCode: 'ISSUE_CREATION_UNCONFIRMED'})).toBe(unconfirmedMessage);
	});

	it('이전 버전이 보낸 확인 불가 안내도 그대로 표시한다', () => {
		expect(githubIssueResultMessage({...event, error: unconfirmedMessage})).toBe(unconfirmedMessage);
	});

	it('생성이 실패하면 실패 사유를 표시한다', () => {
		expect(githubIssueResultMessage({...event, error: 'Repo not found'})).toBe('❌ 이슈 생성 실패: Repo not found');
	});

	it('생성이 확인되면 이슈 링크를 표시한다', () => {
		const issueUrl = 'https://github.com/org/repo/issues/1';
		expect(githubIssueResultMessage({...event, success: true, issueUrl})).toBe(`✅ 이슈가 생성됐어요: ${issueUrl}`);
	});
});

describe('GithubIssueResultConsumer', () => {
	let consumer: GithubIssueResultConsumer;

	beforeEach(() => {
		jest.clearAllMocks();
		mockProjectionReadiness.areReady.mockReturnValue(true);
		consumer = new GithubIssueResultConsumer(
			mockChatService as never,
			mockConfigService as never,
			mockProjectionReadiness as never,
		);
	});

	const baseResult: ChatGithubIssueCreateResult = {
		operationId: 'op-1',
		idempotencyKey: 'key-1',
		channelId: 3,
		teamId: 10,
		projectId: 5,
		requesterId: 42,
		status: 'REJECTED',
		error: {code: 'FORBIDDEN', message: '프로젝트 수정 권한이 없습니다.'},
		occurredAt: '2026-09-26T00:00:00.000Z',
	};

	const kafkaSource = {topic: 'project.chat-github-issue.result', partition: 2, offset: '15'};

	function savedSystemMessage(content: string) {
		const message: MessageBroadcastPayload = {
			_id: new Types.ObjectId('507f1f77bcf86cd799439011'),
			teamId: baseResult.teamId,
			projectId: baseResult.projectId,
			channelId: baseResult.channelId,
			authorId: 0,
			content,
			type: 'SYSTEM',
			attachments: [],
			embeds: [],
			parentMessageId: null,
			threadId: null,
			isEdited: false,
			isPinned: false,
			mentions: [],
			reactions: [],
			createdAt: new Date(baseResult.occurredAt),
			updatedAt: new Date(baseResult.occurredAt),
		};
		return {toObject: jest.fn().mockReturnValue(message)};
	}

	describe('handleCommandResult (REJECTED)', () => {
		it('거부 사유를 담은 시스템 메시지를 저장하고 브로드캐스트한다', async () => {
			const saved = savedSystemMessage('❌ 이슈 생성 실패: 프로젝트 수정 권한이 없습니다.');
			mockChatService.saveSystemMessage.mockResolvedValue(saved);

			await (consumer as unknown as {
				handleCommandResult(event: ChatGithubIssueCreateResult, source: typeof kafkaSource): Promise<void>;
			}).handleCommandResult(baseResult, kafkaSource);

			expect(mockChatService.saveSystemMessage).toHaveBeenCalledWith(
				10,
				3,
				'❌ 이슈 생성 실패: 프로젝트 수정 권한이 없습니다.',
				'system:project.chat-github-issue.result:2:15:3',
			);
			expect(mockChatService.broadcastSystemMessage).toHaveBeenCalledWith(saved);
		});

		it('error가 없으면 알 수 없는 오류 문구를 사용한다', async () => {
			mockChatService.saveSystemMessage.mockResolvedValue(
				savedSystemMessage('❌ 이슈 생성 실패: 알 수 없는 오류'),
			);

			await (consumer as unknown as {
				handleCommandResult(event: ChatGithubIssueCreateResult, source: typeof kafkaSource): Promise<void>;
			}).handleCommandResult({...baseResult, error: null}, kafkaSource);

			expect(mockChatService.saveSystemMessage).toHaveBeenCalledWith(
				10,
				3,
				'❌ 이슈 생성 실패: 알 수 없는 오류',
				'system:project.chat-github-issue.result:2:15:3',
			);
		});
	});

	describe('handleCommandResult (projection 준비 전)', () => {
		it('채널 권한 projection이 준비될 때까지 저장하지 않고 기다린다', async () => {
			mockProjectionReadiness.areReady.mockReturnValueOnce(false).mockReturnValueOnce(false).mockReturnValue(true);
			mockChatService.saveSystemMessage.mockResolvedValue(null);

			await (consumer as unknown as {
				handleCommandResult(event: ChatGithubIssueCreateResult, source: typeof kafkaSource): Promise<void>;
			}).handleCommandResult(baseResult, kafkaSource);

			expect(mockProjectionReadiness.checkCatchup).toHaveBeenCalled();
			expect(mockProjectionReadiness.areReady).toHaveBeenCalledWith(expect.arrayContaining(['channel', 'teamMember']));
			expect(mockChatService.saveSystemMessage).toHaveBeenCalledTimes(1);
		});
	});

	describe('handleCommandResult (재전달)', () => {
		it('이미 저장하고 보낸 메시지면 다시 브로드캐스트하지 않는다', async () => {
			mockChatService.saveSystemMessage.mockResolvedValue(null);

			await (consumer as unknown as {
				handleCommandResult(event: ChatGithubIssueCreateResult, source: typeof kafkaSource): Promise<void>;
			}).handleCommandResult(baseResult, kafkaSource);

			expect(mockChatService.broadcastSystemMessage).not.toHaveBeenCalled();
		});
	});

	describe('handleCommandResult (ACCEPTED)', () => {
		it('시스템 메시지를 저장하거나 브로드캐스트하지 않는다', async () => {
			await (consumer as unknown as {
				handleCommandResult(event: ChatGithubIssueCreateResult, source: typeof kafkaSource): Promise<void>;
			}).handleCommandResult({...baseResult, status: 'ACCEPTED', error: null}, kafkaSource);

			expect(mockChatService.saveSystemMessage).not.toHaveBeenCalled();
			expect(mockChatService.broadcastSystemMessage).not.toHaveBeenCalled();
		});
	});
});
