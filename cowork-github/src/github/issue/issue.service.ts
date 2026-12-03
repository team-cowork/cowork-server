import {isAxiosError} from 'axios';
import {Injectable as injectable, Logger} from '@nestjs/common';
import {AppConfigService} from '../../config/app-config.service.js';
import {GithubApiClient} from '../client/github-api.client.js';
import {CreateIssueDto} from '../dto/create-issue.dto.js';
import {GithubClientError, GithubRateLimitError, IssueCreationUnconfirmedError} from '../github.errors.js';
import {IssueCreationHistory, type IssueResult, type IssueReservation} from './issue-creation-history.js';
import {LabelService} from './label.service.js';

// Give GitHub time to finish an interrupted request before notifying chat that its outcome is unknown.
const RECONCILIATION_WAIT_MS = 5 * 60 * 1000;

@injectable()
export class IssueService {
	private readonly logger = new Logger(IssueService.name);

	constructor(
		private readonly config: AppConfigService,
		private readonly apiClient: GithubApiClient,
		private readonly labelService: LabelService,
		private readonly history: IssueCreationHistory,
	) {}

	private async createIssueOnce(
		dto: CreateIssueDto,
		command?: string,
	): Promise<IssueResult> {
		if (command !== undefined) {
			const record = await this.history.get(command);
			if (record && 'issueNumber' in record) {
				return record;
			}

			if (record) {
				// GitHub may have accepted the POST before this process saved its response.
				// Allow for clock skew between the service and GitHub.
				const since = new Date(record.reservedAt - RECONCILIATION_WAIT_MS).toISOString();
				const found = await this.apiClient.findCreatedIssue(dto, record.marker, since);
				if (!found) {
					if (Date.now() - record.reservedAt > RECONCILIATION_WAIT_MS) {
						throw new IssueCreationUnconfirmedError();
					}

					throw new Error('Cannot confirm the outcome of the previous issue creation');
				}

				return {issueUrl: found.html_url, issueNumber: found.number};
			}
		}

		const labels = this.labelService.resolveLabels(dto);
		await this.labelService.ensureLabelsExist(dto, labels);

		const existingIssues =
			await this.apiClient.searchOpenIssuesByTitle(dto);
		const existingIssue = existingIssues.find(
			issue => issue.title === dto.title,
		);

		if (existingIssue) {
			const newLabels = labels.filter(
				label =>
					existingIssue.labels.every(
						existingLabel =>
							existingLabel.name.toLowerCase() !== label.toLowerCase(),
					),
			);

			if (newLabels.length > 0) {
				await this.apiClient.addLabelsToIssue(
					dto,
					existingIssue.number,
					newLabels,
				);
				this.logger.log('Labels added to existing issue', {
					owner: dto.owner,
					repo: dto.repo,
					issueNumber: existingIssue.number,
					labels: newLabels,
				});
			}

			this.logger.log('Existing issue found', {
				owner: dto.owner,
				repo: dto.repo,
				issueNumber: existingIssue.number,
				issueUrl: existingIssue.html_url,
			});
			return {
				issueUrl: existingIssue.html_url,
				issueNumber: existingIssue.number,
			};
		}

		let reservation: IssueReservation | undefined;
		const result = await this.apiClient.createIssue({
			...dto,
			labels,
		}, command === undefined
			? undefined
			: async () => {
				reservation ??= await this.history.reserve(command);
				return [dto.body, reservation.marker].filter(Boolean).join('\n\n');
			}).catch(async (error: unknown) => {
			const isConnectionFailed = isAxiosError(error)
				&& error.code !== undefined && ['ENOTFOUND', 'EAI_AGAIN', 'ECONNREFUSED'].includes(error.code);
			if (command !== undefined && reservation !== undefined
				&& (isConnectionFailed || error instanceof GithubClientError || error instanceof GithubRateLimitError)) {
				await this.history.release(command, reservation);
			}

			throw error;
		});
		this.logger.log('Issue created', {
			owner: dto.owner,
			repo: dto.repo,
			issueNumber: result.number,
			issueUrl: result.html_url,
			labels,
		});
		return {issueUrl: result.html_url, issueNumber: result.number};
	}

	private async sleep(ms: number): Promise<void> {
		return new Promise(resolve => {
			setTimeout(resolve, ms);
		});
	}

	// Retry-with-backoff: each attempt waits for the previous one to fail.
	private async createIssueWithRetry(
		dto: CreateIssueDto,
		attempt: number,
		maxRetries: number,
		command?: string,
	): Promise<{issueUrl: string; issueNumber: number}> {
		try {
			return await this.createIssueOnce(dto, command);
		} catch (error) {
			if (error instanceof GithubClientError || error instanceof GithubRateLimitError || error instanceof IssueCreationUnconfirmedError) {
				throw error;
			}

			this.logger.error('GitHub API error', {
				owner: dto.owner,
				repo: dto.repo,
				title: dto.title,
				attempt,
				message: (error as Error).message,
			});

			if (attempt >= maxRetries) {
				throw error;
			}

			await this.sleep((2 ** (attempt - 1)) * 1000);
			return this.createIssueWithRetry(dto, attempt + 1, maxRetries, command);
		}
	}

	async createIssue(
		dto: CreateIssueDto,
		command?: string,
	): Promise<IssueResult> {
		const result = await this.createIssueWithRetry(dto, 1, this.config.githubIssueMaxRetries, command);
		if (command !== undefined) {
			await this.history.save(command, result);
		}

		return result;
	}
}
