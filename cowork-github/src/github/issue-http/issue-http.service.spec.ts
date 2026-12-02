import {Test, type TestingModule} from '@nestjs/testing';
import {AppConfigService} from '../../config/app-config.service.js';
import {githubField} from '../github-field.js';
import {IssueHttpApiClient} from './client/issue-http-api.client.js';
import {type CommentResponse, IssueHttpService} from './issue-http.service.js';

describe('IssueHttpService', () => {
	let service: IssueHttpService;
	let apiClient: {
		getIssue: jest.Mock;
		listIssues: jest.Mock;
		listComments: jest.Mock;
		createComment: jest.Mock;
		getComment: jest.Mock;
		updateComment: jest.Mock;
		deleteComment: jest.Mock;
	};

	const baseIssue = {
		number: 1,
		title: 'Bug report',
		state: 'open',
		[githubField.htmlUrl]: 'https://github.com/my-org/my-repo/issues/1',
		user: {login: 'author'},
		labels: [{name: 'bug'}],
		[githubField.createdAt]: '2024-01-01T00:00:00Z',
		[githubField.updatedAt]: '2024-01-02T00:00:00Z',
	};

	const baseComment = {
		id: 100,
		body: 'hello',
		[githubField.htmlUrl]: 'https://github.com/my-org/my-repo/issues/1#issuecomment-100',
		user: {login: 'cowork-bot[bot]'},
		[githubField.performedViaGithubApp]: {id: 123},
		[githubField.createdAt]: '2024-01-01T00:00:00Z',
		[githubField.updatedAt]: '2024-01-01T00:00:00Z',
	};

	beforeEach(async () => {
		apiClient = {
			getIssue: jest.fn(),
			listIssues: jest.fn(),
			listComments: jest.fn(),
			createComment: jest.fn(),
			getComment: jest.fn(),
			updateComment: jest.fn(),
			deleteComment: jest.fn(),
		};

		const module: TestingModule = await Test.createTestingModule({
			providers: [
				IssueHttpService,
				{provide: IssueHttpApiClient, useValue: apiClient},
				{provide: AppConfigService, useValue: {githubAppId: '123'}},
			],
		}).compile();

		service = module.get<IssueHttpService>(IssueHttpService);
	});

	describe('listIssues', () => {
		it('raw 목록 아이템을 응답 DTO로 매핑한다', async () => {
			apiClient.listIssues.mockResolvedValue([baseIssue]);

			const result = await service.listIssues('my-org', 'my-repo', 'all');

			expect(result).toEqual([
				{
					number: 1,
					title: 'Bug report',
					author: 'author',
					state: 'open',
					htmlUrl: 'https://github.com/my-org/my-repo/issues/1',
					labels: ['bug'],
					createdAt: '2024-01-01T00:00:00Z',
					updatedAt: '2024-01-02T00:00:00Z',
				},
			]);
			expect(apiClient.listIssues).toHaveBeenCalledWith(
				'my-org',
				'my-repo',
				'all',
			);
		});

		it('pull_request 필드가 있는 항목은 목록에서 제외한다', async () => {
			apiClient.listIssues.mockResolvedValue([
				baseIssue,
				{...baseIssue, number: 2, [githubField.pullRequest]: {url: 'https://...'}},
			]);

			const result = await service.listIssues('my-org', 'my-repo', 'open');

			expect(result).toHaveLength(1);
			expect(result[0].number).toBe(1);
		});

		it('user가 null이면 author를 ghost로 매핑한다', async () => {
			apiClient.listIssues.mockResolvedValue([{...baseIssue, user: null}]);

			const result = await service.listIssues('my-org', 'my-repo', 'open');

			expect(result[0].author).toBe('ghost');
		});

		it('허용되지 않은 state 값은 GitHub 호출 없이 400 GithubClientError를 던진다', async () => {
			await expect(
				service.listIssues('my-org', 'my-repo', 'invalid'),
			).rejects.toMatchObject({statusCode: 400});
			expect(apiClient.listIssues).not.toHaveBeenCalled();
		});
	});

	describe('createComment', () => {
		it('본문 끝에 작성자 마커를 붙여 GitHub에 전달하고, 응답에는 실제 작성자를 노출한다', async () => {
			apiClient.createComment.mockImplementation(
				async (owner: string, repo: string, issueNumber: number, body: string) =>
					({...baseComment, body}),
			);

			const result = await service.createComment({
				owner: 'my-org',
				repo: 'my-repo',
				issueNumber: 1,
				body: '확인했습니다',
				requesterGithubUsername: 'octocat',
			});

			expect(apiClient.createComment).toHaveBeenCalledWith(
				'my-org',
				'my-repo',
				1,
				expect.stringContaining('<!-- cowork:author=octocat -->'),
			);
			expect(result.author).toBe('octocat');
			expect(result.body).toBe('확인했습니다');
		});
	});

	describe('findCommentByOperation', () => {
		const parameters = {
			owner: 'my-org',
			repo: 'my-repo',
			issueNumber: 1,
			operationId: 'op-1',
			since: '2026-09-26T00:00:00.000Z',
		};

		it('since 이후 댓글에서 operation 마커가 같은 댓글을 찾는다', async () => {
			apiClient.listComments.mockResolvedValue([
				{...baseComment, id: 99, body: '다른 댓글\n\n<!-- cowork:author=octocat operation=op-0 -->'},
				{...baseComment, body: '확인했습니다\n\n<!-- cowork:author=octocat operation=op-1 -->'},
			]);

			const result = await service.findCommentByOperation(parameters);

			expect(apiClient.listComments).toHaveBeenCalledWith('my-org', 'my-repo', 1, {since: parameters.since});
			expect(result).toEqual(expect.objectContaining({id: 100, author: 'octocat', body: '확인했습니다'}));
		});

		it('한 페이지가 가득 찼는데 없으면 없다고 단정하지 않는다', async () => {
			apiClient.listComments.mockResolvedValue(Array.from({length: 100}, () => baseComment));

			await expect(service.findCommentByOperation(parameters)).resolves.toBe('unknown');
		});

		it('다른 앱이나 사용자가 남긴 operation 마커는 찾지 않는다', async () => {
			apiClient.listComments.mockResolvedValue([
				{
					...baseComment,
					body: '확인했습니다\n\n<!-- cowork:author=octocat operation=op-1 -->',
					[githubField.performedViaGithubApp]: null,
				},
			]);

			await expect(service.findCommentByOperation(parameters)).resolves.toBe('absent');
		});

		it('페이지가 덜 찼는데 없으면 absent다', async () => {
			apiClient.listComments.mockResolvedValue([baseComment]);

			await expect(service.findCommentByOperation(parameters)).resolves.toBe('absent');
		});
	});

	describe('commentPages', () => {
		const readPages = async () => {
			const pages: CommentResponse[][] = [];
			for await (const page of service.commentPages('my-org', 'my-repo', 1)) {
				pages.push(page);
			}

			return pages;
		};

		it('첫 페이지가 가득 차면 다음 페이지의 댓글까지 순서대로 반환한다', async () => {
			const firstPage = Array.from({length: 100}, (_, index) => ({...baseComment, id: index + 1}));
			apiClient.listComments.mockResolvedValueOnce(firstPage).mockResolvedValueOnce([{...baseComment, id: 101}]);

			const pages = await readPages();

			expect(pages.map(page => page.map(comment => comment.id))).toEqual([firstPage.map(comment => comment.id), [101]]);
			expect(apiClient.listComments).toHaveBeenNthCalledWith(1, 'my-org', 'my-repo', 1, {page: 1});
			expect(apiClient.listComments).toHaveBeenNthCalledWith(2, 'my-org', 'my-repo', 1, {page: 2});
			expect(apiClient.listComments).toHaveBeenCalledTimes(2);
		});

		it('마커가 있으면 author를 마커 값으로, body는 마커를 제거한 값으로 반환한다', async () => {
			apiClient.listComments.mockResolvedValue([
				{
					...baseComment,
					body: '확인했습니다\n\n<!-- cowork:author=octocat -->',
				},
			]);

			const [result] = await readPages();

			expect(result[0].author).toBe('octocat');
			expect(result[0].body).toBe('확인했습니다');
		});

		it('마커가 없으면 GitHub user.login을 author로 사용한다', async () => {
			apiClient.listComments.mockResolvedValue([baseComment]);

			const [result] = await readPages();

			expect(result[0].author).toBe('cowork-bot[bot]');
			expect(result[0].body).toBe('hello');
		});

		it('우리 앱이 작성하지 않은 댓글은 마커를 무시하고 GitHub user.login을 author로 사용한다', async () => {
			const body = '확인했습니다\n\n<!-- cowork:author=alice -->';
			apiClient.listComments.mockResolvedValue([
				{
					...baseComment,
					body,
					user: {login: 'outsider'},
					[githubField.performedViaGithubApp]: {id: 999},
				},
			]);

			const [result] = await readPages();

			expect(result[0].author).toBe('outsider');
			expect(result[0].body).toBe(body);
		});
	});

	describe('updateComment', () => {
		it('기존 댓글의 작성자 마커를 그대로 유지한다', async () => {
			apiClient.getComment.mockResolvedValue({
				...baseComment,
				body: '이전 내용\n\n<!-- cowork:author=octocat -->',
			});
			apiClient.updateComment.mockImplementation(
				async (owner: string, repo: string, commentId: number, body: string) =>
					({...baseComment, body}),
			);

			const result = await service.updateComment(
				'my-org',
				'my-repo',
				100,
				'수정된 내용',
			);

			expect(apiClient.updateComment).toHaveBeenCalledWith(
				'my-org',
				'my-repo',
				100,
				expect.stringContaining('<!-- cowork:author=octocat -->'),
			);
			expect(result.author).toBe('octocat');
			expect(result.body).toBe('수정된 내용');
		});

		it('우리 앱이 작성하지 않은 댓글에는 작성자 마커를 붙이지 않는다', async () => {
			const githubComment = {
				...baseComment,
				user: {login: 'alice'},
				[githubField.performedViaGithubApp]: null,
			};
			apiClient.getComment.mockResolvedValue(githubComment);
			apiClient.updateComment.mockImplementation(
				async (owner: string, repo: string, commentId: number, body: string) =>
					({...githubComment, body}),
			);

			const result = await service.updateComment('my-org', 'my-repo', 100, '수정된 내용');

			expect(apiClient.updateComment).toHaveBeenCalledWith('my-org', 'my-repo', 100, '수정된 내용');
			expect(result.author).toBe('alice');
			expect(result.body).toBe('수정된 내용');
		});
	});

	describe('deleteComment', () => {
		it('삭제 요청을 그대로 전달한다', async () => {
			apiClient.deleteComment.mockResolvedValue(undefined);

			await service.deleteComment('my-org', 'my-repo', 100);

			expect(apiClient.deleteComment).toHaveBeenCalledWith(
				'my-org',
				'my-repo',
				100,
			);
		});
	});
});
