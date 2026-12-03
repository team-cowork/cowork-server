import {HttpService} from '@nestjs/axios';
import {Injectable as injectable} from '@nestjs/common';
import {firstValueFrom} from 'rxjs';
import {type Nullable} from '../common/nullable.js';
import {githubField} from '../github-field.js';
import {GithubAuthService} from '../auth/github-auth.service.js';
import {GITHUB_API, githubAuthHeaders} from '../constants.js';
import {CreateIssueDto} from '../dto/create-issue.dto.js';
import {requestGithub} from '../github-rate-limit.js';

export type CreatedIssue = {
	number: number;
	html_url: string;
};

export type SearchedIssue = {
	number: number;
	html_url: string;
	title: string;
	labels: Array<{name: string}>;
};

export type GithubLabel = {
	name: string;
};

export type CreateLabelPayload = {
	name: string;
	color: string;
	description?: string;
};

@injectable()
export class GithubApiClient {
	constructor(
		private readonly httpService: HttpService,
		private readonly authService: GithubAuthService,
	) {}

	async createIssue(dto: CreateIssueDto, prepareBody?: () => Promise<string>): Promise<CreatedIssue> {
		const {data} = await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(dto.owner);
			return firstValueFrom(
				this.httpService.post<CreatedIssue>(
					`${GITHUB_API}/repos/${dto.owner}/${dto.repo}/issues`,
					{
						title: dto.title,
						body: prepareBody ? await prepareBody() : dto.body,
						labels: dto.labels,
						assignees: dto.assignees,
					},
					{headers: githubAuthHeaders(token)},
				),
			);
		});
		return {number: data.number, [githubField.htmlUrl]: data.html_url};
	}

	async findCreatedIssue(dto: CreateIssueDto, marker: string, since: string, page = 1): Promise<CreatedIssue | undefined> {
		type ListedIssue = CreatedIssue & {body: Nullable<string>; pull_request?: unknown};
		const {data} = await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(dto.owner);
			return firstValueFrom(this.httpService.get<ListedIssue[]>(
				`${GITHUB_API}/repos/${dto.owner}/${dto.repo}/issues`,
				{
					params: {
						state: 'all', since, [githubField.perPage]: 100, page,
					}, headers: githubAuthHeaders(token),
				},
			));
		});
		const found = data.find(issue => issue.pull_request === undefined && issue.body?.split(/\r?\n/v).includes(marker));
		return found ?? (data.length === 100 ? this.findCreatedIssue(dto, marker, since, page + 1) : undefined);
	}

	async searchOpenIssuesByTitle(dto: CreateIssueDto): Promise<SearchedIssue[]> {
		const escapedTitle = dto.title
			.replaceAll('\\', '\\\\')
			.replaceAll('"', String.raw`\"`);
		const query = `repo:${dto.owner}/${dto.repo} is:issue is:open in:title "${escapedTitle}"`;
		const {data} = await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(dto.owner);
			return firstValueFrom(
				this.httpService.get<{items: SearchedIssue[]}>(
					`${GITHUB_API}/search/issues`,
					{
						params: {q: query},
						headers: githubAuthHeaders(token),
					},
				),
			);
		});
		return data.items.map(item => ({
			number: item.number,
			[githubField.htmlUrl]: item.html_url,
			title: item.title,
			labels: (item.labels ?? []).map(l => ({name: l.name})),
		}));
	}

	async addLabelsToIssue(
		dto: CreateIssueDto,
		issueNumber: number,
		labels: string[],
	): Promise<void> {
		await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(dto.owner);
			return firstValueFrom(
				this.httpService.post(
					`${GITHUB_API}/repos/${dto.owner}/${dto.repo}/issues/${issueNumber}/labels`,
					{labels},
					{headers: githubAuthHeaders(token)},
				),
			);
		});
	}

	async listLabels(dto: CreateIssueDto): Promise<string[]> {
		const {data} = await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(dto.owner);
			return firstValueFrom(
				this.httpService.get<GithubLabel[]>(
					`${GITHUB_API}/repos/${dto.owner}/${dto.repo}/labels`,
					{params: {[githubField.perPage]: 100}, headers: githubAuthHeaders(token)},
				),
			);
		});
		return data.map(label => label.name);
	}

	async createLabel(
		dto: CreateIssueDto,
		label: CreateLabelPayload,
	): Promise<void> {
		await requestGithub(async () => {
			const token = await this.authService.getInstallationToken(dto.owner);
			return firstValueFrom(
				this.httpService.post(
					`${GITHUB_API}/repos/${dto.owner}/${dto.repo}/labels`,
					label,
					{headers: githubAuthHeaders(token)},
				),
			);
		});
	}
}
