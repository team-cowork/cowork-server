import {HttpModule} from '@nestjs/axios';
import {
	Inject as inject,
	Logger,
	Module as nestModule,
	type OnModuleDestroy,
} from '@nestjs/common';
import {Redis} from 'ioredis';
import {AppConfigService} from '../../config/app-config.service.js';
import {REDIS_CLIENT} from '../constants.js';
import {GithubAuthService} from './github-auth.service.js';

const redisLogger = new Logger('Redis');

// Without an error listener, ioredis prints "Unhandled error event" as plain text to stderr.
export function logRedisErrors(redis: Redis): Redis {
	redis.on('error', (error: Error) => {
		redisLogger.error(`Redis connection error: ${error.message}`);
	});
	return redis;
}

@nestModule({
	imports: [HttpModule],
	providers: [
		{
			provide: REDIS_CLIENT,
			useFactory: (config: AppConfigService) =>
				logRedisErrors(new Redis({
					host: config.redisHost,
					port: config.redisPort,
					lazyConnect: true,
				})),
			inject: [AppConfigService],
		},
		GithubAuthService,
	],
	exports: [GithubAuthService, REDIS_CLIENT],
})
export class GithubAuthModule implements OnModuleDestroy {
	constructor(@inject(REDIS_CLIENT) private readonly redis: Redis) {}

	onModuleDestroy(): void {
		this.redis.disconnect();
	}
}
