import {createHash} from 'node:crypto';
import {
	Injectable as injectable,
	Logger,
	type OnModuleDestroy,
	type OnModuleInit,
} from '@nestjs/common';
import {ConfigService} from '@nestjs/config';
import {type Redis} from 'ioredis';
import {type Nullable} from '../../common/type/nullable.js';
import {connectRedis} from '../../common/util/redis-client.util.js';
import {type Embed} from '../schema/message.schema.js';
import {fetchPreview} from './fetch-preview.js';
import {parsePreview} from './preview-metadata.js';

@injectable()
export class LinkPreviewService implements OnModuleInit, OnModuleDestroy {
	private readonly logger = new Logger(LinkPreviewService.name);
	private readonly pending = new Map<string, Promise<Nullable<Embed>>>();
	private readonly waiting: Array<() => void> = [];
	private active = 0;
	private cache!: Redis;

	constructor(private readonly config: ConfigService) {}

	private async load(url: string): Promise<Nullable<Embed>> {
		const key = `chat:link-preview:v1:${createHash('sha256').update(url).digest('hex')}`;
		const cached = await this.cache.get(key).catch(() => null);
		if (cached !== null) {
			return JSON.parse(cached) as Nullable<Embed>;
		}

		const embed = await fetchPreview(url)
			.then(({pageUrl, html}) => parsePreview(url, pageUrl, html))
			.catch(() => null);
		await this.cache.set(key, JSON.stringify(embed), 'EX', embed ? 3600 : 60).catch(() => undefined);
		return embed;
	}

	private async loadWhenReady(url: string): Promise<Nullable<Embed>> {
		if (this.active < 32) {
			this.active++;
		} else {
			await new Promise<void>(resolve => {
				this.waiting.push(resolve);
			});
		}

		try {
			return await this.load(url);
		} finally {
			const next = this.waiting.shift();
			if (next) {
				next();
			} else {
				this.active--;
			}
		}
	}

	onModuleInit(): void {
		this.cache = connectRedis(this.config, this.logger, {enableOfflineQueue: false, commandTimeout: 1000});
	}

	onModuleDestroy(): void {
		this.cache.disconnect();
	}

	async get(url: string): Promise<Nullable<Embed>> {
		const existing = this.pending.get(url);
		if (existing) {
			return existing;
		}

		const result = this.loadWhenReady(url);
		this.pending.set(url, result);
		try {
			return await result;
		} finally {
			this.pending.delete(url);
		}
	}
}
