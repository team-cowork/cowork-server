import {Controller as controller, Logger} from '@nestjs/common';
import {
	Ctx as messageContext,
	EventPattern as eventPattern,
	KafkaContext,
	Payload as messagePayload,
} from '@nestjs/microservices';
import {plainToInstance} from 'class-transformer';
import {validate} from 'class-validator';
import {commitKafkaOffset} from '../kafka/commit-kafka-offset.js';
import {GithubBackfillService, type GithubSyncTarget} from './github-backfill.service.js';
import {GithubSyncCommandDto} from './github-sync-command.dto.js';

export const GITHUB_SYNC_COMMAND_TOPIC = 'github.sync.command.v1';

@controller()
export class GithubSyncCommandController {
	private readonly logger = new Logger(GithubSyncCommandController.name);

	constructor(private readonly backfillService: GithubBackfillService) {}

	private async toTarget(data: unknown): Promise<GithubSyncTarget | undefined> {
		if (data === null || typeof data !== 'object') {
			return undefined;
		}

		const command = plainToInstance(GithubSyncCommandDto, data);
		const errors = await validate(command, {whitelist: true});
		if (errors.length > 0) {
			return undefined;
		}

		switch (command.target) {
			case 'REPOSITORY': {
				return {type: 'REPOSITORY', owner: command.owner, repo: command.repo!};
			}

			case 'TIMELINE': {
				return {
					type: 'TIMELINE', owner: command.owner, repo: command.repo!, number: command.number!,
				};
			}

			case 'PROJECT': {
				return {type: 'PROJECT', owner: command.owner, projectNumber: command.projectNumber!};
			}

			case 'ORG_REPOSITORIES': {
				return {type: 'ORG_REPOSITORIES', installationId: command.installationId!, owner: command.owner};
			}
		}
	}

	// A sync can take minutes, so save the job, queue it and commit right away. Waiting here would block other
	// commands in the consumer group (merge, approve, issue writes). A failed save skips the commit for redelivery. (Sean-mn, 2026-12-06T12:02:16Z)
	@eventPattern(GITHUB_SYNC_COMMAND_TOPIC)
	async handleCommand(
		@messagePayload() data: unknown,
		@messageContext() context: KafkaContext,
	): Promise<void> {
		const target = await this.toTarget(data);
		if (target === undefined) {
			this.logger.error('Invalid GitHub sync command, skipping message');
		} else {
			await this.backfillService.submit(target);
		}

		await commitKafkaOffset(context);
	}
}
