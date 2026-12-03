import {createHash} from 'node:crypto';
import {Controller as controller, Logger} from '@nestjs/common';
import {
	Ctx as messageContext,
	EventPattern as eventPattern,
	KafkaContext,
	Payload as messagePayload,
} from '@nestjs/microservices';
import {plainToInstance} from 'class-transformer';
import {validate} from 'class-validator';
import {isPresent} from './common/nullable.js';
import {CreateIssueDto} from './dto/create-issue.dto.js';
import {IssueService} from './issue/issue.service.js';
import {withGithubRateLimitRetry} from './github-rate-limit.js';
import {GithubClientError, IssueCreationUnconfirmedError} from './github.errors.js';
import {IssueResultProducer} from './kafka/issue-result.producer.js';
import {commitKafkaOffset} from './kafka/commit-kafka-offset.js';

@controller()
export class GithubController {
	private readonly logger = new Logger(GithubController.name);

	constructor(
		private readonly issueService: IssueService,
		private readonly issueResultProducer: IssueResultProducer,
	) {}

	private commandKey(dto: CreateIssueDto, context: KafkaContext): string {
		const {timestamp, offset} = context.getMessage();
		const fingerprint = createHash('sha256').update(JSON.stringify([timestamp, dto])).digest('hex');
		return `${context.getTopic()}:${context.getPartition()}:${offset}:${fingerprint}`;
	}

	private async processMessage(data: unknown, context: KafkaContext): Promise<void> {
		if (data === null || typeof data !== 'object') {
			this.logger.error('Invalid payload type, skipping message');
			return;
		}

		const dto = plainToInstance(CreateIssueDto, data);
		const errors = await validate(dto, {whitelist: true});

		if (errors.length > 0) {
			this.logger.error('Invalid payload, skipping message', {
				errors: errors.map(error => error.toString()),
			});
			if (isPresent(dto.channelId) && isPresent(dto.teamId)) {
				await this.issueResultProducer.send({
					channelId: dto.channelId,
					teamId: dto.teamId,
					success: false,
					error: '잘못된 이슈 생성 요청입니다.',
				});
			}

			return;
		}

		try {
			const command = isPresent(dto.channelId) && isPresent(dto.teamId)
				? this.commandKey(dto, context)
				: undefined;
			const result = await this.issueService.createIssue(dto, command);
			if (isPresent(dto.channelId) && isPresent(dto.teamId)) {
				await this.issueResultProducer.send({
					channelId: dto.channelId,
					teamId: dto.teamId,
					success: true,
					issueUrl: result.issueUrl,
					issueNumber: result.issueNumber,
				});
			}
		} catch (error) {
			if (error instanceof GithubClientError || error instanceof IssueCreationUnconfirmedError) {
				this.logger.error('Issue creation failed', {
					owner: dto.owner,
					repo: dto.repo,
					title: dto.title,
					statusCode: error instanceof GithubClientError ? error.statusCode : undefined,
					message: error.message,
				});
				if (isPresent(dto.channelId) && isPresent(dto.teamId)) {
					await this.issueResultProducer.send({
						channelId: dto.channelId,
						teamId: dto.teamId,
						success: false,
						errorCode: error instanceof IssueCreationUnconfirmedError ? 'ISSUE_CREATION_UNCONFIRMED' : undefined,
						error: error.message,
					});
				}

				return;
			}

			this.logger.error('Issue command will be redelivered', {
				owner: dto.owner,
				repo: dto.repo,
				title: dto.title,
				message: (error as Error).message,
			});

			throw error;
		}
	}

	@eventPattern('github.issue.create')
	async handleIssueCreate(
		@messagePayload() data: unknown,
		@messageContext() context: KafkaContext,
	): Promise<void> {
		await withGithubRateLimitRetry(context, async () => this.processMessage(data, context));
		await commitKafkaOffset(context);
	}
}
