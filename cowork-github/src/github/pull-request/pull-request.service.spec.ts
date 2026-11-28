import {Test, type TestingModule} from '@nestjs/testing';
import {githubField} from '../github-field.js';
import {GithubClientError} from '../github.errors.js';
import {PullRequestApiClient} from './client/pull-request-api.client.js';
import {PullRequestService} from './pull-request.service.js';

describe('PullRequestService', () => {
	let service: PullRequestService;
	let apiClient: {
		getPullRequest: jest.Mock;
		listPullRequests: jest.Mock;
		listPullRequestFiles: jest.Mock;
		listPullRequestReviews: jest.Mock;
		getCollaboratorPermission: jest.Mock;
		mergePullRequest: jest.Mock;
		approvePullRequest: jest.Mock;
		closePullRequest: jest.Mock;
		deleteBranch: jest.Mock;
	};

	const basePr = {
		number: 1,
		title: 'Add feature',
		body: 'desc',
		state: 'open',
		merged: false,
		mergeable: true,
		[githubField.mergeableState]: 'clean',
		[githubField.htmlUrl]: 'https://github.com/my-org/my-repo/pull/1',
		user: {login: 'author'},
		head: {ref: 'feature/foo', repo: {[githubField.fullName]: 'my-org/my-repo'}},
		base: {ref: 'main', repo: {[githubField.fullName]: 'my-org/my-repo'}},
	};

	beforeEach(async () => {
		apiClient = {
			getPullRequest: jest.fn(),
			listPullRequests: jest.fn(),
			listPullRequestFiles: jest.fn(),
			listPullRequestReviews: jest.fn(),
			getCollaboratorPermission: jest.fn(),
			mergePullRequest: jest.fn(),
			approvePullRequest: jest.fn(),
			closePullRequest: jest.fn(),
			deleteBranch: jest.fn(),
		};

		const module: TestingModule = await Test.createTestingModule({
			providers: [
				PullRequestService,
				{provide: PullRequestApiClient, useValue: apiClient},
			],
		}).compile();

		service = module.get<PullRequestService>(PullRequestService);
	});

	describe('getPullRequestDetail', () => {
		it('PR 조회와 리뷰 조회를 동시에 시작한다', async () => {
			const pending = Promise.withResolvers<typeof basePr>();
			apiClient.getPullRequest.mockReturnValue(pending.promise);
			apiClient.listPullRequestReviews.mockResolvedValue([]);

			const result = service.getPullRequestDetail('my-org', 'my-repo', 1);
			await Promise.resolve();

			expect(apiClient.listPullRequestReviews).toHaveBeenCalledWith('my-org', 'my-repo', 1);
			pending.resolve(basePr);
			await result;
		});

		it('승인 리뷰가 있으면 reviewDecision을 APPROVED로 계산한다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.listPullRequestReviews.mockResolvedValue([
				{
					user: {login: 'reviewer'},
					state: 'APPROVED',
					[githubField.submittedAt]: '2024-01-01T00:00:00Z',
				},
			]);

			const result = await service.getPullRequestDetail('my-org', 'my-repo', 1);

			expect(result.reviewDecision).toBe('APPROVED');
			expect(result.author).toBe('author');
			expect(result.mergeableState).toBe('clean');
		});

		it('같은 리뷰어의 최신 상태가 CHANGES_REQUESTED면 그 값을 우선한다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.listPullRequestReviews.mockResolvedValue([
				{
					user: {login: 'reviewer'},
					state: 'APPROVED',
					[githubField.submittedAt]: '2024-01-01T00:00:00Z',
				},
				{
					user: {login: 'reviewer'},
					state: 'CHANGES_REQUESTED',
					[githubField.submittedAt]: '2024-01-02T00:00:00Z',
				},
			]);

			const result = await service.getPullRequestDetail('my-org', 'my-repo', 1);

			expect(result.reviewDecision).toBe('CHANGES_REQUESTED');
		});

		it('리뷰가 없으면 reviewDecision은 null이다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.listPullRequestReviews.mockResolvedValue([]);

			const result = await service.getPullRequestDetail('my-org', 'my-repo', 1);

			expect(result.reviewDecision).toBeNull();
		});

		it('승인이 반려(DISMISSED)되면 그 사용자의 표는 결정에서 제외한다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.listPullRequestReviews.mockResolvedValue([
				{
					user: {login: 'reviewer'},
					state: 'APPROVED',
					[githubField.submittedAt]: '2024-01-01T00:00:00Z',
				},
				{
					user: {login: 'reviewer'},
					state: 'DISMISSED',
					[githubField.submittedAt]: '2024-01-02T00:00:00Z',
				},
			]);

			const result = await service.getPullRequestDetail('my-org', 'my-repo', 1);

			expect(result.reviewDecision).toBeNull();
		});
	});

	describe('listPullRequests', () => {
		const baseListItem = {
			number: 1,
			title: 'Add feature',
			body: 'desc',
			state: 'closed',
			draft: false,
			[githubField.mergedAt]: '2024-01-02T00:00:00Z',
			[githubField.htmlUrl]: 'https://github.com/my-org/my-repo/pull/1',
			user: {login: 'author'},
			labels: [{name: 'bug'}, {name: 'enhancement'}],
			head: {ref: 'feature/foo', repo: null},
			base: {ref: 'main', repo: null},
			[githubField.createdAt]: '2024-01-01T00:00:00Z',
			[githubField.updatedAt]: '2024-01-03T00:00:00Z',
		};

		it('raw 목록 아이템을 요약 DTO로 매핑한다', async () => {
			apiClient.listPullRequests.mockResolvedValue([baseListItem]);

			const result = await service.listPullRequests('my-org', 'my-repo', 'all');

			expect(result).toEqual([
				{
					number: 1,
					title: 'Add feature',
					body: 'desc',
					author: 'author',
					state: 'closed',
					draft: false,
					merged: true,
					htmlUrl: 'https://github.com/my-org/my-repo/pull/1',
					labels: ['bug', 'enhancement'],
					headRef: 'feature/foo',
					baseRef: 'main',
					createdAt: '2024-01-01T00:00:00Z',
					updatedAt: '2024-01-03T00:00:00Z',
				},
			]);
			expect(apiClient.listPullRequests).toHaveBeenCalledWith(
				'my-org',
				'my-repo',
				'all',
			);
		});

		it('merged_at이 null이면 merged는 false다', async () => {
			apiClient.listPullRequests.mockResolvedValue([
				{...baseListItem, [githubField.mergedAt]: null},
			]);

			const result = await service.listPullRequests(
				'my-org',
				'my-repo',
				'open',
			);

			expect(result[0].merged).toBe(false);
		});

		it('labels가 비어 있으면 빈 배열로 매핑한다', async () => {
			apiClient.listPullRequests.mockResolvedValue([
				{...baseListItem, labels: []},
			]);

			const result = await service.listPullRequests(
				'my-org',
				'my-repo',
				'open',
			);

			expect(result[0].labels).toEqual([]);
		});

		it('user가 null(탈퇴 계정)이면 author를 ghost로 매핑한다', async () => {
			apiClient.listPullRequests.mockResolvedValue([
				{...baseListItem, user: null},
			]);

			const result = await service.listPullRequests(
				'my-org',
				'my-repo',
				'open',
			);

			expect(result[0].author).toBe('ghost');
		});

		it('허용되지 않은 state 값은 GitHub 호출 없이 400 GithubClientError를 던진다', async () => {
			await expect(
				service.listPullRequests('my-org', 'my-repo', 'invalid'),
			).rejects.toMatchObject({statusCode: 400});
			expect(apiClient.listPullRequests).not.toHaveBeenCalled();
		});
	});

	describe('mergePullRequest', () => {
		const parameters = {
			owner: 'my-org',
			repo: 'my-repo',
			prNumber: 1,
			requesterGithubUsername: 'octocat',
		};

		it('이미 머지된 PR은 권한 검증 없이 409를 던진다', async () => {
			apiClient.getPullRequest.mockResolvedValue({...basePr, state: 'closed', merged: true});

			await expect(
				service.mergePullRequest(parameters),
			).rejects.toMatchObject({statusCode: 409, message: '이미 머지된 PR입니다.'});
			expect(apiClient.getCollaboratorPermission).not.toHaveBeenCalled();
			expect(apiClient.mergePullRequest).not.toHaveBeenCalled();
		});

		it('머지 없이 닫힌 PR은 권한 검증 없이 409를 던진다', async () => {
			apiClient.getPullRequest.mockResolvedValue({...basePr, state: 'closed'});

			await expect(service.mergePullRequest(parameters)).rejects.toMatchObject({
				statusCode: 409,
				message: '닫힌 PR은 머지할 수 없습니다.',
			});
			expect(apiClient.getCollaboratorPermission).not.toHaveBeenCalled();
			expect(apiClient.mergePullRequest).not.toHaveBeenCalled();
		});

		it('쓰기 권한이 없으면 403 GithubClientError를 던진다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'read',
			});

			await expect(service.mergePullRequest(parameters)).rejects.toMatchObject({
				statusCode: 403,
			});
			expect(apiClient.mergePullRequest).not.toHaveBeenCalled();
		});

		it('머지 성공 시 같은 저장소 브랜치는 자동 삭제한다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'write',
			});
			apiClient.mergePullRequest.mockResolvedValue(undefined);
			apiClient.deleteBranch.mockResolvedValue(undefined);

			const result = await service.mergePullRequest(parameters);

			expect(result.alreadyMerged).toBe(false);
			expect(apiClient.deleteBranch).toHaveBeenCalledWith(
				'my-org',
				'my-repo',
				'feature/foo',
			);
		});

		it('포크에서 온 PR은 브랜치를 삭제하지 않는다', async () => {
			apiClient.getPullRequest.mockResolvedValue({
				...basePr,
				head: {ref: 'feature/foo', repo: {[githubField.fullName]: 'other/fork'}},
			});
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'write',
			});
			apiClient.mergePullRequest.mockResolvedValue(undefined);

			await service.mergePullRequest(parameters);

			expect(apiClient.deleteBranch).not.toHaveBeenCalled();
		});

		it('head.repo와 base.repo가 모두 null이면 브랜치를 삭제하지 않는다', async () => {
			apiClient.getPullRequest.mockResolvedValue({
				...basePr,
				head: {ref: 'feature/foo', repo: null},
				base: {ref: 'main', repo: null},
			});
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'write',
			});
			apiClient.mergePullRequest.mockResolvedValue(undefined);

			await service.mergePullRequest(parameters);

			expect(apiClient.deleteBranch).not.toHaveBeenCalled();
		});

		it('브랜치 삭제 실패는 머지 결과에 영향을 주지 않는다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'write',
			});
			apiClient.mergePullRequest.mockResolvedValue(undefined);
			apiClient.deleteBranch.mockRejectedValue(new Error('branch protected'));

			const result = await service.mergePullRequest(parameters);

			expect(result.alreadyMerged).toBe(false);
		});

		it('GitHub가 405를 반환하면 mergeable_state를 포함한 409 에러로 변환한다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'write',
			});
			apiClient.mergePullRequest.mockRejectedValue(
				new GithubClientError('Not mergeable', 405),
			);

			const promise = service.mergePullRequest(parameters);

			await expect(promise).rejects.toMatchObject({statusCode: 409});
			await expect(promise).rejects.toThrow('clean');
		});
	});

	describe('approvePullRequest', () => {
		const parameters = {
			owner: 'my-org',
			repo: 'my-repo',
			prNumber: 1,
			requesterGithubUsername: 'octocat',
		};

		it('닫히거나 머지된 PR이면 GitHub 호출 없이 409를 던진다', async () => {
			apiClient.getPullRequest.mockResolvedValue({...basePr, state: 'closed', merged: true});

			await expect(service.approvePullRequest(parameters)).rejects.toMatchObject({
				statusCode: 409,
			});
			expect(apiClient.getCollaboratorPermission).not.toHaveBeenCalled();
			expect(apiClient.approvePullRequest).not.toHaveBeenCalled();
		});

		it('PR 작성자 본인이면 GitHub 호출 없이 403을 던진다', async () => {
			apiClient.getPullRequest.mockResolvedValue({
				...basePr,
				user: {login: 'octocat'},
			});

			await expect(service.approvePullRequest(parameters)).rejects.toMatchObject({
				statusCode: 403,
			});
			expect(apiClient.getCollaboratorPermission).not.toHaveBeenCalled();
			expect(apiClient.approvePullRequest).not.toHaveBeenCalled();
		});

		it('대소문자가 달라도 본인 PR이면 차단한다', async () => {
			apiClient.getPullRequest.mockResolvedValue({
				...basePr,
				user: {login: 'Octocat'},
			});

			await expect(service.approvePullRequest(parameters)).rejects.toMatchObject({
				statusCode: 403,
			});
		});

		it('쓰기 권한이 없으면 403을 던진다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'none',
			});

			await expect(service.approvePullRequest(parameters)).rejects.toMatchObject({
				statusCode: 403,
			});
			expect(apiClient.approvePullRequest).not.toHaveBeenCalled();
		});

		it('권한이 충분하고 본인이 아니면 승인한다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'write',
			});
			apiClient.approvePullRequest.mockResolvedValue(undefined);

			const result = await service.approvePullRequest(parameters);

			expect(result.prUrl).toBe(basePr.html_url);
			expect(apiClient.approvePullRequest).toHaveBeenCalledWith(
				'my-org',
				'my-repo',
				1,
			);
		});
	});
	describe('closePullRequest', () => {
		const parameters = {
			owner: 'my-org',
			repo: 'my-repo',
			prNumber: 1,
			requesterGithubUsername: 'octocat',
		};

		it('이미 머지된 PR이면 GitHub 호출 없이 409를 던진다', async () => {
			apiClient.getPullRequest.mockResolvedValue({...basePr, state: 'closed', merged: true});

			await expect(service.closePullRequest(parameters)).rejects.toMatchObject({
				statusCode: 409,
				message: '이미 머지된 PR입니다.',
			});
			expect(apiClient.getCollaboratorPermission).not.toHaveBeenCalled();
			expect(apiClient.closePullRequest).not.toHaveBeenCalled();
		});

		it('이미 닫힌 PR이면 GitHub 호출 없이 409를 던진다', async () => {
			apiClient.getPullRequest.mockResolvedValue({...basePr, state: 'closed'});

			await expect(service.closePullRequest(parameters)).rejects.toMatchObject({
				statusCode: 409,
				message: '이미 닫힌 PR입니다.',
			});
			expect(apiClient.closePullRequest).not.toHaveBeenCalled();
		});

		it('쓰기 권한이 없으면 403을 던진다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'read',
			});

			await expect(service.closePullRequest(parameters)).rejects.toMatchObject({
				statusCode: 403,
			});
			expect(apiClient.closePullRequest).not.toHaveBeenCalled();
		});

		it('열린 PR이고 쓰기 권한이 있으면 닫는다', async () => {
			apiClient.getPullRequest.mockResolvedValue(basePr);
			apiClient.getCollaboratorPermission.mockResolvedValue({
				permission: 'maintain',
			});
			apiClient.closePullRequest.mockResolvedValue(undefined);

			const result = await service.closePullRequest(parameters);

			expect(result).toEqual({prUrl: basePr.html_url, prNumber: 1});
			expect(apiClient.closePullRequest).toHaveBeenCalledWith(
				'my-org',
				'my-repo',
				1,
			);
		});
	});
});
