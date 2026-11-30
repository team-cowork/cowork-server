import {Test, type TestingModule} from '@nestjs/testing';
import {AppConfigService} from '../../../config/app-config.service.js';
import {githubField} from '../../github-field.js';
import {GithubAuthService} from '../../auth/github-auth.service.js';
import {REDIS_CLIENT} from '../../constants.js';
import {PULL_REQUEST_FILES_TTL_SECONDS} from '../../github.cache.js';
import {ProjectBoardWebhookHandler} from '../../project-board/project-board-webhook.handler.js';
import {PullRequestService} from '../../pull-request/pull-request.service.js';
import {GithubReadModelEventProducers} from '../kafka/github-read-model-event-producers.js';
import {GithubBackfillService} from '../github-backfill.service.js';
import {TeamGithubProducer} from '../kafka/team-github.producer.js';
import {RepoEventProducer} from '../kafka/repo-event.producer.js';
import {GithubWebhookController} from './github-webhook.controller.js';
import {GithubWebhookSignatureGuard} from './github-webhook-signature.guard.js';

describe('GithubWebhookController', () => {
	let controller: GithubWebhookController;
	let producer: {send: jest.Mock};
	let repoEventProducer: {send: jest.Mock};
	let readModelProducers: {
		repo: {send: jest.Mock};
		issue: {send: jest.Mock};
		pullRequest: {send: jest.Mock};
		label: {send: jest.Mock};
		issueComment: {send: jest.Mock};
	};
	let pullRequestService: {listPullRequestFiles: jest.Mock};
	let redis: {incr: jest.Mock; get: jest.Mock; set: jest.Mock; del: jest.Mock};
	let authService: {cacheInstallation: jest.Mock; evictInstallation: jest.Mock};
	let projectBoardWebhookHandler: {handleProjectItem: jest.Mock; handleProject: jest.Mock; handleContentChanged: jest.Mock};

	beforeEach(async () => {
		producer = {send: jest.fn()};
		repoEventProducer = {send: jest.fn()};
		readModelProducers = {
			repo: {send: jest.fn()},
			issue: {send: jest.fn()},
			pullRequest: {send: jest.fn()},
			label: {send: jest.fn()},
			issueComment: {send: jest.fn()},
		};
		pullRequestService = {listPullRequestFiles: jest.fn().mockResolvedValue([])};
		authService = {cacheInstallation: jest.fn(), evictInstallation: jest.fn()};
		projectBoardWebhookHandler = {
			handleProjectItem: jest.fn(), handleProject: jest.fn(), handleContentChanged: jest.fn(),
		};
		redis = {
			incr: jest.fn().mockResolvedValue(5),
			get: jest.fn().mockResolvedValue(null),
			set: jest.fn().mockResolvedValue('OK'),
			del: jest.fn().mockResolvedValue(1),
		};

		const module: TestingModule = await Test.createTestingModule({
			controllers: [GithubWebhookController],
			providers: [
				{provide: GithubBackfillService, useValue: {enqueue: jest.fn()}},
				{provide: TeamGithubProducer, useValue: producer},
				{provide: RepoEventProducer, useValue: repoEventProducer},
				{provide: GithubReadModelEventProducers, useValue: readModelProducers},
				{provide: PullRequestService, useValue: pullRequestService},
				{provide: GithubAuthService, useValue: authService},
				{provide: REDIS_CLIENT, useValue: redis},
				{provide: AppConfigService, useValue: {githubAppId: '123'}},
				{provide: ProjectBoardWebhookHandler, useValue: projectBoardWebhookHandler},
			],
		})
			.overrideGuard(GithubWebhookSignatureGuard)
			.useValue({canActivate: () => true})
			.compile();

		controller = module.get<GithubWebhookController>(GithubWebhookController);
	});

	it('installation.deleted 이벤트는 인증 캐시를 정리하고 team.github.disconnected를 발행한다', async () => {
		const result = await controller.handle('installation', {
			action: 'deleted',
			installation: {id: 42, account: {login: 'my-org'}},
		});

		expect(result).toEqual({ok: true});
		expect(authService.evictInstallation).toHaveBeenCalledWith('my-org', 42);
		expect(redis.incr).toHaveBeenCalledWith('github:installation:revision:42');
		expect(producer.send).toHaveBeenCalledWith('team.github.disconnected', {
			installationId: 42,
			revision: 5,
		});
	});

	it('installation.created 이벤트는 인증 캐시만 갱신하고 팀 연결 이벤트는 발행하지 않는다', async () => {
		await controller.handle('installation', {
			action: 'created',
			installation: {id: 42, account: {login: 'my-org'}},
		});

		expect(authService.cacheInstallation).toHaveBeenCalledWith('my-org', 42);
		expect(producer.send).not.toHaveBeenCalled();
	});

	it('installation.suspend 이벤트는 연동을 끊지 않는다', async () => {
		await controller.handle('installation', {
			action: 'suspend',
			installation: {id: 42, account: {login: 'my-org'}},
		});

		expect(producer.send).not.toHaveBeenCalled();
		expect(authService.evictInstallation).not.toHaveBeenCalled();
	});

	it('push 이벤트는 github.repo.event를 발행한다', async () => {
		await controller.handle('push', {
			ref: 'refs/heads/main',
			pusher: {name: 'octocat'},
			commits: [{}, {}],
			repository: {[githubField.fullName]: 'my-org/my-repo'},
		});

		expect(repoEventProducer.send).toHaveBeenCalledWith({
			owner: 'my-org',
			repo: 'my-repo',
			eventType: 'push',
			action: 'pushed',
			summary: '📦 octocat님이 main에 커밋 2개를 푸시했습니다.',
		});
	});

	it('pull_request 이벤트는 github.repo.event와 PR state를 둘 다 발행한다', async () => {
		await controller.handle('pull_request', {
			action: 'opened',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			[githubField.pullRequest]: {
				number: 7,
				title: 'Add feature',
				[githubField.htmlUrl]: 'https://github.com/my-org/my-repo/pull/7',
				state: 'open',
				draft: false,
				merged: false,
				user: {login: 'octocat'},
				labels: [{name: 'bug'}],
				head: {ref: 'feature'},
				base: {ref: 'main'},
				[githubField.createdAt]: '2026-01-01T00:00:00Z',
				[githubField.updatedAt]: '2026-01-02T00:00:00Z',
			},
		});

		expect(repoEventProducer.send).toHaveBeenCalledWith({
			owner: 'my-org',
			repo: 'my-repo',
			eventType: 'pull_request',
			action: 'opened',
			summary:
        '🔀 PR #7 opened: Add feature (https://github.com/my-org/my-repo/pull/7)',
		});
		expect(pullRequestService.listPullRequestFiles).toHaveBeenCalledWith('my-org', 'my-repo', 7);
		expect(readModelProducers.pullRequest.send).toHaveBeenCalledWith(expect.objectContaining({
			owner: 'my-org',
			repo: 'my-repo',
			number: 7,
			title: 'Add feature',
			author: 'octocat',
			labels: ['bug'],
			headRef: 'feature',
			baseRef: 'main',
			files: [],
		}));
	});

	it('PR state 발행이 실패하면 예외가 전파된다(재시도 대상이 되도록)', async () => {
		readModelProducers.pullRequest.send.mockRejectedValue(new Error('kafka down'));

		await expect(controller.handle('pull_request', {
			action: 'synchronize',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			[githubField.pullRequest]: {number: 7, user: {login: 'octocat'}},
		})).rejects.toThrow('kafka down');
	});

	it.each(['opened', 'synchronize', 'reopened'])(
		'pull_request의 %s 액션에서 파일 목록 조회가 실패해도 files 없이 state를 발행한다',
		async action => {
			pullRequestService.listPullRequestFiles.mockRejectedValue(new Error('rate limited'));

			const result = await controller.handle('pull_request', {
				action,
				repository: {[githubField.fullName]: 'my-org/my-repo'},
				[githubField.pullRequest]: {number: 7, user: {login: 'octocat'}, state: 'open'},
			});

			expect(result).toEqual({ok: true});
			expect(redis.get).not.toHaveBeenCalled();
			expect(redis.set).not.toHaveBeenCalled();
			const [sentEvent] = readModelProducers.pullRequest.send.mock.calls[0] as [Record<string, unknown>];
			expect(sentEvent.number).toBe(7);
			expect(sentEvent.state).toBe('open');
			expect(sentEvent.files).toBeUndefined();
		},
	);

	it.each([
		['pull_request', 'pullRequest', {[githubField.pullRequest]: {number: 7, user: {login: 'octocat'}}}],
		['issues', 'issue', {issue: {number: 3, user: {login: 'octocat'}}}],
	] as const)('%s state 발행이 실패하면 재시도 중복을 막도록 알림을 발행하지 않는다', async (eventName, key, body) => {
		readModelProducers[key].send.mockRejectedValue(new Error('kafka down'));

		await expect(controller.handle(eventName, {
			action: 'edited',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			...body,
		})).rejects.toThrow('kafka down');
		expect(repoEventProducer.send).not.toHaveBeenCalled();
	});

	it('알림(github.repo.event) 발행이 실패해도 ok를 반환하고 PR state는 발행된다', async () => {
		repoEventProducer.send.mockRejectedValue(new Error('kafka down'));

		const result = await controller.handle('pull_request', {
			action: 'synchronize',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			[githubField.pullRequest]: {number: 7, user: {login: 'octocat'}},
		});

		expect(result).toEqual({ok: true});
		expect(readModelProducers.pullRequest.send).toHaveBeenCalled();
	});

	it('pull_request의 labeled 액션에서 캐시가 없으면 파일 목록을 다시 조회해 싣고 만료 시간과 함께 캐시한다', async () => {
		const files = [{
			filename: 'a.kt', status: 'modified', additions: 1, deletions: 0, patch: null,
		}];
		pullRequestService.listPullRequestFiles.mockResolvedValue(files);

		await controller.handle('pull_request', {
			action: 'labeled',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			[githubField.pullRequest]: {number: 7, user: {login: 'octocat'}},
		});

		expect(pullRequestService.listPullRequestFiles).toHaveBeenCalledWith('my-org', 'my-repo', 7);
		expect(redis.set).toHaveBeenCalledWith(
			'github:pr-files:my-org/my-repo#7',
			JSON.stringify(files),
			'EX',
			PULL_REQUEST_FILES_TTL_SECONDS,
		);
		const [sentEvent] = readModelProducers.pullRequest.send.mock.calls[0] as [Record<string, unknown>];
		expect(sentEvent.files).toEqual(files);
	});

	it('pull_request의 labeled 액션에서 캐시를 채우려던 조회가 실패해도 files 없이 state를 발행한다', async () => {
		pullRequestService.listPullRequestFiles.mockRejectedValue(new Error('rate limited'));

		const result = await controller.handle('pull_request', {
			action: 'closed',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			[githubField.pullRequest]: {
				number: 7, user: {login: 'octocat'}, state: 'closed', merged: true,
			},
		});

		expect(result).toEqual({ok: true});
		expect(redis.set).not.toHaveBeenCalled();
		const [sentEvent] = readModelProducers.pullRequest.send.mock.calls[0] as [Record<string, unknown>];
		expect(sentEvent.state).toBe('closed');
		expect(sentEvent.files).toBeUndefined();
	});

	it('pull_request의 labeled 액션에서는 캐시된 파일 목록을 그대로 실어 보낸다(compaction 안전)', async () => {
		const cachedFiles = [{
			filename: 'a.kt', status: 'modified', additions: 1, deletions: 0, patch: null,
		}];
		redis.get.mockResolvedValue(JSON.stringify(cachedFiles));

		await controller.handle('pull_request', {
			action: 'labeled',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			[githubField.pullRequest]: {number: 7, user: {login: 'octocat'}},
		});

		expect(redis.get).toHaveBeenCalledWith('github:pr-files:my-org/my-repo#7');
		expect(pullRequestService.listPullRequestFiles).not.toHaveBeenCalled();
		const [sentEvent] = readModelProducers.pullRequest.send.mock.calls[0] as [Record<string, unknown>];
		expect(sentEvent.files).toEqual(cachedFiles);
	});

	it('base 브랜치가 바뀌면 synchronize가 아니어도 파일 목록을 다시 조회하고 캐시에 저장한다', async () => {
		pullRequestService.listPullRequestFiles.mockResolvedValue([
			{
				filename: 'b.kt', status: 'added', additions: 5, deletions: 0, patch: null,
			},
		]);

		await controller.handle('pull_request', {
			action: 'edited',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			[githubField.pullRequest]: {number: 7, user: {login: 'octocat'}},
			changes: {base: {ref: {from: 'develop'}}},
		});

		expect(pullRequestService.listPullRequestFiles).toHaveBeenCalledWith('my-org', 'my-repo', 7);
		expect(redis.set).toHaveBeenCalledWith(
			'github:pr-files:my-org/my-repo#7',
			JSON.stringify([{
				filename: 'b.kt', status: 'added', additions: 5, deletions: 0, patch: null,
			}]),
			'EX',
			PULL_REQUEST_FILES_TTL_SECONDS,
		);
	});

	it('issues 이벤트는 이슈 state를 발행한다', async () => {
		await controller.handle('issues', {
			action: 'edited',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			issue: {
				number: 3,
				title: '버그 리포트',
				[githubField.htmlUrl]: 'https://github.com/my-org/my-repo/issues/3',
				state: 'open',
				user: {login: 'octocat'},
				labels: [{name: 'bug'}],
				[githubField.createdAt]: '2026-01-01T00:00:00Z',
				[githubField.updatedAt]: '2026-01-02T00:00:00Z',
			},
		});

		expect(readModelProducers.issue.send).toHaveBeenCalledWith({
			owner: 'my-org',
			repo: 'my-repo',
			number: 3,
			title: '버그 리포트',
			author: 'octocat',
			state: 'open',
			htmlUrl: 'https://github.com/my-org/my-repo/issues/3',
			labels: ['bug'],
			createdAt: '2026-01-01T00:00:00Z',
			updatedAt: '2026-01-02T00:00:00Z',
			deleted: false,
			sourceOccurredAt: '2026-01-02T00:00:00Z',
		});
	});

	it('installation_repositories 이벤트는 추가된 repo를 발행하고 제거된 repo를 삭제 처리한다', async () => {
		await controller.handle('installation_repositories', {
			action: 'added',
			installation: {id: 42},
			[githubField.repositoriesAdded]: [{[githubField.fullName]: 'my-org/new-repo', private: true}],
			[githubField.repositoriesRemoved]: [{[githubField.fullName]: 'my-org/old-repo', private: false}],
		});

		expect(readModelProducers.repo.send).toHaveBeenCalledWith(expect.objectContaining({
			installationId: 42,
			owner: 'my-org',
			repo: 'new-repo',
			private: true,
			htmlUrl: 'https://github.com/my-org/new-repo',
			deleted: false,
		}));
		expect(readModelProducers.repo.send).toHaveBeenCalledWith(expect.objectContaining({
			repo: 'old-repo',
			deleted: true,
		}));
	});

	it('repository 이름이 바뀌면 이전 이름을 삭제 처리하고 새 이름을 발행한다', async () => {
		await controller.handle('repository', {
			action: 'renamed',
			installation: {id: 42},
			repository: {[githubField.fullName]: 'my-org/new-name', private: false},
			changes: {repository: {name: {from: 'old-name'}}},
		});

		expect(readModelProducers.repo.send).toHaveBeenCalledWith(expect.objectContaining({
			fullName: 'my-org/old-name',
			deleted: true,
		}));
		expect(readModelProducers.repo.send).toHaveBeenCalledWith(expect.objectContaining({
			fullName: 'my-org/new-name',
			deleted: false,
		}));
	});

	it('repository 이름의 대소문자만 바뀌면 이전 이름을 삭제 처리하지 않는다', async () => {
		await controller.handle('repository', {
			action: 'renamed',
			installation: {id: 42},
			repository: {[githubField.fullName]: 'my-org/my-repo', private: false},
			changes: {repository: {name: {from: 'My-Repo'}}},
		});

		expect(readModelProducers.repo.send).toHaveBeenCalledTimes(1);
		expect(readModelProducers.repo.send).toHaveBeenCalledWith(expect.objectContaining({deleted: false}));
	});

	it('repository 삭제 이벤트는 해당 repo만 삭제 처리한다', async () => {
		await controller.handle('repository', {
			action: 'deleted',
			installation: {id: 42},
			repository: {[githubField.fullName]: 'my-org/my-repo', private: false},
		});

		expect(readModelProducers.repo.send).toHaveBeenCalledTimes(1);
		expect(readModelProducers.repo.send).toHaveBeenCalledWith(expect.objectContaining({
			fullName: 'my-org/my-repo',
			deleted: true,
		}));
	});

	it('label 이벤트는 라벨 state를 발행한다', async () => {
		await controller.handle('label', {
			action: 'created',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			label: {name: 'bug', color: 'd73a4a'},
		});

		expect(readModelProducers.label.send).toHaveBeenCalledWith(expect.objectContaining({
			owner: 'my-org',
			repo: 'my-repo',
			name: 'bug',
			color: 'd73a4a',
			deleted: false,
		}));
	});

	it('label 이름이 바뀌면 이전 이름을 삭제 처리하고 새 이름을 발행한다', async () => {
		await controller.handle('label', {
			action: 'edited',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			label: {name: 'defect', color: 'd73a4a'},
			changes: {name: {from: 'bug'}},
		});

		expect(readModelProducers.label.send).toHaveBeenCalledWith(expect.objectContaining({
			name: 'bug',
			deleted: true,
		}));
		expect(readModelProducers.label.send).toHaveBeenCalledWith(expect.objectContaining({
			name: 'defect',
			deleted: false,
		}));
	});

	it('label 이름의 대소문자만 바뀌면 이전 이름을 삭제 처리하지 않는다', async () => {
		await controller.handle('label', {
			action: 'edited',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			label: {name: 'bug', color: 'd73a4a'},
			changes: {name: {from: 'Bug'}},
		});

		expect(readModelProducers.label.send).toHaveBeenCalledTimes(1);
		expect(readModelProducers.label.send).toHaveBeenCalledWith(expect.objectContaining({name: 'bug', deleted: false}));
	});

	it('issue_comment 이벤트는 숨은 마커에서 실제 작성자를 복원해 댓글 state를 발행한다', async () => {
		await controller.handle('issue_comment', {
			action: 'created',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			issue: {number: 3},
			comment: {
				id: 99,
				body: '확인했습니다\n\n<!-- cowork:author=real-author -->',
				[githubField.htmlUrl]: 'https://github.com/my-org/my-repo/issues/3#issuecomment-99',
				user: {login: 'cowork-bot'},
				[githubField.performedViaGithubApp]: {id: 123},
				[githubField.createdAt]: '2026-01-01T00:00:00Z',
				[githubField.updatedAt]: '2026-01-01T00:00:00Z',
			},
		});

		expect(readModelProducers.issueComment.send).toHaveBeenCalledWith(expect.objectContaining({
			owner: 'my-org',
			repo: 'my-repo',
			commentId: 99,
			parentType: 'ISSUE',
			parentNumber: 3,
			author: 'real-author',
			body: '확인했습니다',
		}));
	});

	it('issue_comment 이벤트에서 우리 앱이 작성하지 않은 댓글은 마커를 무시하고 user.login을 작성자로 쓴다', async () => {
		const body = '확인했습니다\n\n<!-- cowork:author=alice -->';
		await controller.handle('issue_comment', {
			action: 'created',
			repository: {[githubField.fullName]: 'my-org/my-repo'},
			issue: {number: 3},
			comment: {
				id: 99,
				body,
				user: {login: 'outsider'},
			},
		});

		expect(readModelProducers.issueComment.send).toHaveBeenCalledWith(expect.objectContaining({
			author: 'outsider',
			body,
		}));
	});

	it('repository 정보가 없으면 이벤트를 발행하지 않는다', async () => {
		await controller.handle('push', {ref: 'refs/heads/main'});

		expect(repoEventProducer.send).not.toHaveBeenCalled();
	});

	it('projects_v2_item과 projects_v2 이벤트는 Project 보드 처리기로 넘긴다', async () => {
		const itemPayload = {action: 'edited', organization: {login: 'my-org'}, [githubField.projectsV2Item]: {[githubField.nodeId]: 'PVTI_1', [githubField.projectNodeId]: 'PVT_1'}};
		const projectPayload = {action: 'edited', organization: {login: 'my-org'}, [githubField.projectsV2]: {[githubField.nodeId]: 'PVT_1', number: 3}};

		await controller.handle('projects_v2_item', itemPayload);
		await controller.handle('projects_v2', projectPayload);

		expect(projectBoardWebhookHandler.handleProjectItem).toHaveBeenCalledWith(itemPayload);
		expect(projectBoardWebhookHandler.handleProject).toHaveBeenCalledWith(projectPayload);
	});

	it('이슈와 PR 이벤트는 content가 들어 있는 Project item을 다시 읽게 한다', async () => {
		await controller.handle('issues', {
			action: 'edited',
			repository: {[githubField.fullName]: 'My-Org/app'},
			issue: {[githubField.nodeId]: 'I_1', number: 1, title: 't'},
		});
		await controller.handle('pull_request', {
			action: 'edited',
			repository: {[githubField.fullName]: 'My-Org/app'},
			[githubField.pullRequest]: {[githubField.nodeId]: 'PR_1', number: 2, title: 't'},
		});

		expect(projectBoardWebhookHandler.handleContentChanged).toHaveBeenCalledWith('My-Org', 'I_1');
		expect(projectBoardWebhookHandler.handleContentChanged).toHaveBeenCalledWith('My-Org', 'PR_1');
	});

	it('알 수 없는 이벤트는 무시하고 ok를 반환한다', async () => {
		const result = await controller.handle('star', {});

		expect(result).toEqual({ok: true});
		expect(producer.send).not.toHaveBeenCalled();
		expect(repoEventProducer.send).not.toHaveBeenCalled();
	});
});
