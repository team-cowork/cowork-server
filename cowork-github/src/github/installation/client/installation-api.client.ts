import {HttpService} from '@nestjs/axios';
import {Injectable as injectable} from '@nestjs/common';
import {firstValueFrom} from 'rxjs';
import {githubField} from '../../github-field.js';
import {GithubAuthService} from '../../auth/github-auth.service.js';
import {GITHUB_API, githubAuthHeaders} from '../../constants.js';
import {rethrowGithubError} from '../../github.errors.js';

export type GithubRepoSummary = {
	name: string;
	fullName: string;
	private: boolean;
	htmlUrl: string;
};

type GithubRepo = {
	name: string;
	full_name: string;
	private: boolean;
	html_url: string;
};

type ListInstallationRepositoriesResponse = {
	total_count: number;
	repositories: GithubRepo[];
};

@injectable()
export class InstallationApiClient {
	constructor(
		private readonly httpService: HttpService,
		private readonly authService: GithubAuthService,
	) {}

	async listRepositories(owner: string): Promise<GithubRepoSummary[]> {
		const token = await this.authService.getInstallationToken(owner);
		const requestHeaders = githubAuthHeaders(token);
		const repositories: GithubRepoSummary[] = [];
		try {
			for (let page = 1; ; page++) {
				// eslint-disable-next-line no-await-in-loop -- 다음 페이지가 필요한지는 이전 응답으로만 알 수 있다.
				const {data, headers} = await firstValueFrom(
					this.httpService.get<ListInstallationRepositoriesResponse>(
						`${GITHUB_API}/installation/repositories`,
						{params: {[githubField.perPage]: 100, page}, headers: requestHeaders},
					),
				);
				repositories.push(...data.repositories.map(repo => ({
					name: repo.name,
					fullName: repo.full_name,
					private: repo.private,
					htmlUrl: repo.html_url,
				})));
				if (typeof headers.link !== 'string' || !headers.link.includes('rel="next"')) {
					return repositories;
				}
			}
		} catch (error) {
			rethrowGithubError(error);
		}
	}
}
