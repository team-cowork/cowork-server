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
import {fetchPreview, webUrl} from './fetch-preview.js';
import {asPreviewError, PreviewError} from './preview-error.js';
import {parsePreview} from './preview-metadata.js';

function urlHash(url: string): string {
	return createHash('sha256').update(url).digest('hex');
}

@injectable()
export class LinkPreviewService implements OnModuleInit, OnModuleDestroy {
	private readonly logger = new Logger(LinkPreviewService.name);
	private readonly pending = new Map<string, Promise<Embed>>();
	private readonly waiting: Array<() => void> = [];
	private active = 0;
	private cache!: Redis;

	constructor(private readonly config: ConfigService) {}

	private async load(url: string): Promise<Embed> {
		const key = `chat:link-preview:v1:${urlHash(url)}`;
		const cached = await this.cache.get(key).catch(() => null);
		if (cached !== null) {
			const embed = JSON.parse(cached) as Nullable<Embed>;
			if (embed === null) {
				throw new PreviewError('cache', 'cached_failure');
			}

			return embed;
		}

		let stage: 'request' | 'metadata' = 'request';
		let embed: Nullable<Embed> = null;
		try {
			const {pageUrl, html} = await fetchPreview(url);
			stage = 'metadata';
			embed = parsePreview(url, pageUrl, html);
			if (embed === null) {
				throw new PreviewError(stage, 'no_metadata');
			}

			return embed;
		} catch (error) {
			throw asPreviewError(stage, error);
		} finally {
			await this.cache.set(key, JSON.stringify(embed), 'EX', embed ? 3600 : 60).catch(() => undefined);
		}
	}

	private async loadWhenReady(url: string): Promise<Embed> {
		if (this.active < 32) {
			this.active++;
		} else if (this.waiting.length >= 256) {
			// Previews are best-effort, so a burst drops new work instead of queueing it without bound. (Sean-mn, 2026-12-10T03:11:36Z)
			throw new PreviewError('queue', 'queue_full');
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

	async get(url: string, messageId: string): Promise<Nullable<Embed>> {
		let result = this.pending.get(url);
		if (!result) {
			result = this.loadWhenReady(url).finally(() => {
				this.pending.delete(url);
			});
			this.pending.set(url, result);
		}

		try {
			return await result;
		} catch (error) {
			if (!(error instanceof PreviewError)) {
				throw asPreviewError('cache', error);
			}

			this.logger.warn({
				message: 'Link preview unavailable', messageId, host: webUrl(url)?.hostname, urlHash: urlHash(url),
				stage: error.stage, reason: error.message,
			});
			return null;
		}
	}
}
