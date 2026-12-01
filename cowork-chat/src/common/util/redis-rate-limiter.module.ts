import {Module as nestModule} from '@nestjs/common';
import {RedisRateLimiter} from './redis-rate-limiter.js';

// 한도와 Redis 연결을 모듈마다 따로 두지 않도록 limiter를 한 곳에서만 등록한다.
@nestModule({
	providers: [RedisRateLimiter],
	exports: [RedisRateLimiter],
})
export class RedisRateLimiterModule {}
