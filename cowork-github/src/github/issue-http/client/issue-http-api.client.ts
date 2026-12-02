import {HttpService} from '@nestjs/axios';
import {Injectable as injectable} from '@nestjs/common';
import {firstValueFrom} from 'rxjs';
import {type Nullable} from '../../common/nullable.js';
import {githubField} from '../../github-field.js';
import {GithubAuthService} from '../../auth/github-auth.service.js';
import {GITHUB_API, githubAuthHeaders} from '../../constants.js';
import {requestGithub} from '../../github-rate-limit.js';
import {rethrowGithubError} from '../../github.errors.js';

export type IssueDetail = {
	number: number;
	title: string;
	state: string;
	html_url: string;
	user: Nullable<{login: string}>;
	labels: Array<{name: string}>;
	created_at: string;
	updated_at: string;
	// GitHub의 이슈 목록 API는 PR도 함께 반환하며, PR인 항목에만 이 필드가 존재한다.
	pull_request?: unknown;
};

export type GithubComment = {
	id: number;
	body: string;
	html_url: string;
	user: Nullable<{login: string}>;
	performed_via_github_app?: Nullable<{id: number}>;
	created_at: string;
	updated_at: string;
};

export const COMMENT_PAGE_SIZE = 100;

@injectable()
export class IssueHttpApiClient {
	constructor(
		private readonly httpService: HttpService,
		private readonly authService: GithubAuthService,
	) {}

	// MVP: per_page=100 단일 페이지만 조회. 100개 초과 이슈 페이지네이션은 후속 과제.
	async listIssues(
		owner: string,
		repo: string,
		state: string,
	): Promise<IssueDetail[]> {
		const token = await this.authService.getInstallationToken(owner);
		try {
			const {data} = await firstValueFrom(
				this.httpService.get<IssueDetail[]>(
					`${GITHUB_API}/repos/${owner}/${repo}/issues`,
					{
						headers: githubAuthHeaders(token),
						params: {
							state,
							[githubField.perPage]: 100,
							sort: 'created',
							direction: 'desc',
						},
					},
				),
			);
			return data;
		} catch (error) {
			rethrowGithubError(error);
		}
	}

	async listComments(
		owner: string,
		repo: string,
		issueNumber: number,
		{page = 1, since}: {page?: number; since?: string} = {},
	): Promise<GithubComment[]> {
		const {data} = await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(owner);
			return firstValueFrom(
				this.httpService.get<GithubComment[]>(
					`${GITHUB_API}/repos/${owner}/${repo}/issues/${issueNumber}/comments`,
					{params: {[githubField.perPage]: COMMENT_PAGE_SIZE, page, since}, headers: githubAuthHeaders(token)},
				),
			);
		});
		return data;
	}

	async createComment(
		owner: string,
		repo: string,
		issueNumber: number,
		body: string,
	): Promise<GithubComment> {
		const {data} = await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(owner);
			return firstValueFrom(
				this.httpService.post<GithubComment>(
					`${GITHUB_API}/repos/${owner}/${repo}/issues/${issueNumber}/comments`,
					{body},
					{headers: githubAuthHeaders(token)},
				),
			);
		});
		return data;
	}

	async getComment(
		owner: string,
		repo: string,
		commentId: number,
	): Promise<GithubComment> {
		const {data} = await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(owner);
			return firstValueFrom(
				this.httpService.get<GithubComment>(
					`${GITHUB_API}/repos/${owner}/${repo}/issues/comments/${commentId}`,
					{headers: githubAuthHeaders(token)},
				),
			);
		});
		return data;
	}

	async updateComment(
		owner: string,
		repo: string,
		commentId: number,
		body: string,
	): Promise<GithubComment> {
		const {data} = await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(owner);
			return firstValueFrom(
				this.httpService.patch<GithubComment>(
					`${GITHUB_API}/repos/${owner}/${repo}/issues/comments/${commentId}`,
					{body},
					{headers: githubAuthHeaders(token)},
				),
			);
		});
		return data;
	}

	async deleteComment(
		owner: string,
		repo: string,
		commentId: number,
	): Promise<void> {
		await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(owner);
			return firstValueFrom(
				this.httpService.delete(
					`${GITHUB_API}/repos/${owner}/${repo}/issues/comments/${commentId}`,
					{headers: githubAuthHeaders(token)},
				),
			);
		});
	}
}
