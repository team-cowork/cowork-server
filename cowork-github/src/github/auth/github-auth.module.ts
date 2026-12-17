import {HttpModule} from '@nestjs/axios';
import {
	Inject as inject,
	Logger,
	Module as nestModule,
	type OnApplicationShutdown,
} from '@nestjs/common';
import {Redis} from 'ioredis';
import {AppConfigService} from '../../config/app-config.service.js';
import {GITHUB_HTTP_TIMEOUT_MS, REDIS_CLIENT} from '../constants.js';
import {GithubAuthService} from './github-auth.service.js';

const redisLogger = new Logger('Redis');

// Error 리스너가 없으면 ioredis가 "Unhandled error event"를 stderr에 평문으로 출력한다.
export function logRedisErrors(redis: Redis): Redis {
	redis.on('error', (error: Error) => {
		redisLogger.error(`Redis connection error: ${error.message}`);
	});
	return redis;
}

@nestModule({
	imports: [HttpModule.register({timeout: GITHUB_HTTP_TIMEOUT_MS})],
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
export class GithubAuthModule implements OnApplicationShutdown {
	constructor(@inject(REDIS_CLIENT) private readonly redis: Redis) {}

	// HTTP 서버와 Kafka consumer가 닫힌 뒤에 연결을 끊는다. onModuleDestroy는 그보다 먼저 실행된다.
	onApplicationShutdown(): void {
		this.redis.disconnect();
	}
}
