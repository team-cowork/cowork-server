import {randomUUID} from 'node:crypto';
import {Inject as inject, Injectable as injectable} from '@nestjs/common';
import type {Redis} from 'ioredis';
import {REDIS_CLIENT} from '../constants.js';
import {githubCacheKeys, ISSUE_COMMAND_HISTORY_TTL_SECONDS} from '../github.cache.js';

export type IssueResult = {issueUrl: string; issueNumber: number};
export type IssueReservation = {marker: string; reservedAt: number};
type IssueCreation = IssueResult | IssueReservation;

@injectable()
export class IssueCreationHistory {
	constructor(@inject(REDIS_CLIENT) private readonly redis: Redis) {}

	async get(command: string): Promise<IssueCreation | undefined> {
		const stored = await this.redis.get(githubCacheKeys.issueCreation(command));
		return stored === null ? undefined : JSON.parse(stored) as IssueCreation;
	}

	async reserve(command: string): Promise<IssueReservation> {
		const reservation = {marker: `<!-- cowork-issue:${randomUUID()} -->`, reservedAt: Date.now()};
		const reserved = await this.redis.set(
			githubCacheKeys.issueCreation(command), JSON.stringify(reservation), 'EX', ISSUE_COMMAND_HISTORY_TTL_SECONDS, 'NX',
		);
		if (reserved !== 'OK') {
			throw new Error('Issue creation is already in progress');
		}

		return reservation;
	}

	async save(command: string, result: IssueResult): Promise<void> {
		await this.redis.set(githubCacheKeys.issueCreation(command), JSON.stringify(result), 'EX', ISSUE_COMMAND_HISTORY_TTL_SECONDS);
	}

	async release(command: string, reservation: IssueReservation): Promise<void> {
		await this.redis.eval(
			'if redis.call(\'GET\', KEYS[1]) == ARGV[1] then return redis.call(\'DEL\', KEYS[1]) end return 0',
			1,
			githubCacheKeys.issueCreation(command),
			JSON.stringify(reservation),
		);
	}
}
