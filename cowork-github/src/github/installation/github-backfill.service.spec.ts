import type {Redis} from 'ioredis';
import type {IssueHttpService} from '../issue-http/issue-http.service.js';
import type {LabelHttpService} from '../label-http/label-http.service.js';
import type {PullRequestService} from '../pull-request/pull-request.service.js';
import type {InstallationApiClient} from './client/installation-api.client.js';
import {GithubBackfillService} from './github-backfill.service.js';
import type {GithubReadModelEventProducers} from './kafka/github-read-model-event-producers.js';

const producer = () => ({send: jest.fn(), sendSyncCompleted: jest.fn()});

describe('GithubBackfillService', () => {
	let producers: Record<'repo' | 'issue' | 'pullRequest' | 'label' | 'issueComment', ReturnType<typeof producer>>;
	let labelHttpService: {listLabels: jest.Mock};
	let issueHttpService: {listIssues: jest.Mock; commentPages: jest.Mock};
	let timeline: {sync: jest.Mock};
	let redis: Record<'get' | 'set' | 'eval' | 'pttl' | 'hget' | 'hgetall' | 'hdel', jest.Mock>;
	let pullRequestService: {listPullRequests: jest.Mock; getPullRequestDetail: jest.Mock; listPullRequestFiles: jest.Mock};
	let service: GithubBackfillService;

	beforeEach(() => {
		producers = {
			repo: producer(), issue: producer(), pullRequest: producer(), label: producer(), issueComment: producer(),
		};
		labelHttpService = {listLabels: jest.fn().mockResolvedValue([{name: 'bug', color: 'd73a4a'}])};
		timeline = {sync: jest.fn()};
		redis = {
			get: jest.fn().mockResolvedValue(null),
			set: jest.fn().mockResolvedValue('OK'),
			eval: jest.fn(),
			pttl: jest.fn().mockResolvedValue(1000),
			hget: jest.fn().mockResolvedValue(null),
			hgetall: jest.fn().mockResolvedValue({}),
			hdel: jest.fn(),
		};
		issueHttpService = {
			listIssues: jest.fn().mockResolvedValue([{number: 1, updatedAt: '2026-01-01T00:00:00Z'}]),
			commentPages: jest.fn().mockReturnValue([[{id: 10, updatedAt: '2026-01-01T00:00:00Z'}]]),
		};
		pullRequestService = {
			listPullRequests: jest.fn().mockResolvedValue([{
				number: 2, title: 'PR', body: 'desc', headRef: 'feature', baseRef: 'main', updatedAt: '2026-01-01T00:00:00Z',
			}]),
			getPullRequestDetail: jest.fn().mockResolvedValue({}),
			listPullRequestFiles: jest.fn().mockResolvedValue([]),
		};
		service = Object.assign(new GithubBackfillService(), {
			timelineSyncService: timeline,
			installationApiClient: {listRepositories: jest.fn().mockResolvedValue([])} as unknown as InstallationApiClient,
			issueHttpService: issueHttpService as unknown as IssueHttpService,
			pullRequestService: pullRequestService as unknown as PullRequestService,
			labelHttpService: labelHttpService as unknown as LabelHttpService,
			producers: producers as unknown as GithubReadModelEventProducers,
			redis: redis as unknown as Redis,
		});
	});

	it('repo 동기화는 토픽마다 데이터를 모두 보낸 뒤 완료 마커를 보낸다', async () => {
		const firstPage = Array.from({length: 100}, (_, index) => ({id: index + 1}));
		issueHttpService.commentPages.mockReturnValue([firstPage, [{id: 101}]]);

		await service.enqueue({type: 'REPOSITORY', owner: 'my-org', repo: 'my-repo'});

		for (const name of ['label', 'issue', 'pullRequest', 'issueComment'] as const) {
			const lastSend = Math.max(...producers[name].send.mock.invocationCallOrder);
			const [markerOrder] = producers[name].sendSyncCompleted.mock.invocationCallOrder;
			expect(markerOrder).toBeGreaterThan(lastSend);
			expect(producers[name].sendSyncCompleted).toHaveBeenCalledWith(expect.objectContaining({
				recordType: 'SYNC_COMPLETED', owner: 'my-org', repo: 'my-repo',
			}));
		}

		expect(producers.issueComment.send).toHaveBeenCalledTimes(202);
		expect(producers.issueComment.send).toHaveBeenCalledWith(expect.objectContaining({parentType: 'ISSUE', parentNumber: 1, commentId: 101}));
		expect(producers.issueComment.send).toHaveBeenCalledWith(expect.objectContaining({parentType: 'PULL_REQUEST', parentNumber: 2, commentId: 101}));
		expect(redis.eval).toHaveBeenCalled();
	});

	it('두 번째 댓글 페이지 조회가 실패하면 동기화 완료 마커를 보내지 않는다', async () => {
		issueHttpService.commentPages.mockImplementationOnce(function * () {
			yield [{id: 10, updatedAt: '2026-01-01T00:00:00Z'}];
			throw new Error('Failed to fetch comments');
		});

		await service.enqueue({type: 'REPOSITORY', owner: 'my-org', repo: 'my-repo'});

		expect(producers.issueComment.send).toHaveBeenCalledTimes(1);
		expect(producers.issueComment.sendSyncCompleted).not.toHaveBeenCalled();
	});

	it('all 최신 100건에 없는 오래된 열린 이슈도 중복 없이 보낸다', async () => {
		issueHttpService.listIssues.mockImplementation(async (_owner: string, _repo: string, state: string) =>
			(state === 'open'
				? [{number: 1, updatedAt: '2026-01-01T00:00:00Z'}, {number: 3, updatedAt: '2025-01-01T00:00:00Z'}]
				: [{number: 1, updatedAt: '2026-01-01T00:00:00Z'}]));

		await service.enqueue({type: 'REPOSITORY', owner: 'my-org', repo: 'my-repo'});

		expect(producers.issue.send.mock.calls.map(([event]: [{number: number}]) => event.number)).toEqual([1, 3]);
	});

	it('이미 대기 중인 대상은 다시 넣지 않는다', async () => {
		const target = {type: 'REPOSITORY', owner: 'my-org', repo: 'my-repo'} as const;

		await Promise.all([service.enqueue(target), service.enqueue(target)]);

		expect(labelHttpService.listLabels).toHaveBeenCalledTimes(1);
	});

	it('다른 레플리카가 같은 대상의 락을 잡고 있으면 동기화하지 않는다', async () => {
		redis.set.mockResolvedValue(null);

		await service.enqueue({type: 'REPOSITORY', owner: 'my-org', repo: 'my-repo'});

		expect(labelHttpService.listLabels).not.toHaveBeenCalled();
		expect(producers.label.sendSyncCompleted).not.toHaveBeenCalled();
	});

	it('기동 시 손상된 작업 레코드는 건너뛰고 나머지 작업을 다시 넣는다', async () => {
		const target = {type: 'REPOSITORY', owner: 'my-org', repo: 'my-repo'} as const;
		redis.hgetall.mockResolvedValue({broken: '{', 'repo:my-org/my-repo': JSON.stringify(target)});
		const enqueue = jest.spyOn(service, 'enqueue').mockResolvedValue();

		await expect(service.onApplicationBootstrap()).resolves.toBeUndefined();

		expect(enqueue).toHaveBeenCalledTimes(1);
		expect(enqueue).toHaveBeenCalledWith(target);
	});

	it('PR 목록 응답만으로 PR 상태를 보내고 상세 조회를 하지 않는다', async () => {
		await service.enqueue({type: 'REPOSITORY', owner: 'my-org', repo: 'my-repo'});

		expect(pullRequestService.getPullRequestDetail).not.toHaveBeenCalled();
		expect(producers.pullRequest.send).toHaveBeenCalledWith(expect.objectContaining({
			number: 2, title: 'PR', body: 'desc', headRef: 'feature', baseRef: 'main',
		}));
	});

	it.each([
		[{type: 'REPOSITORY', owner: 'My-Org', repo: 'My-Repo'}, 'repo:my-org/my-repo'],
		[{type: 'PROJECT', owner: 'My-Org', projectNumber: 3}, 'project:my-org#3'],
		[{type: 'ORG_REPOSITORIES', installationId: 1, owner: 'My-Org'}, 'org:my-org'],
		[{
			type: 'TIMELINE', owner: 'My-Org', repo: 'My-Repo', number: 4,
		}, 'timeline:my-org/my-repo#4'],
	] as const)('대상 키는 owner와 repo 대소문자를 구분하지 않는다 %#', async (target, key) => {
		redis.set.mockResolvedValue(null);

		await service.enqueue(target);

		expect(redis.set).toHaveBeenCalledWith(`github:sync:lock:${key}`, expect.any(String), 'PX', expect.any(Number), 'NX');
	});
});
