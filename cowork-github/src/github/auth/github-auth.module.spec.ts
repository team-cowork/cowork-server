import {Logger} from '@nestjs/common';
import type {Redis} from 'ioredis';
import {GithubAuthModule, logRedisErrors} from './github-auth.module.js';

describe('GithubAuthModule Redis client', () => {
	afterEach(() => {
		jest.restoreAllMocks();
	});

	it('logs Redis errors through the Nest logger instead of leaving them unhandled', () => {
		const loggerError = jest.spyOn(Logger.prototype, 'error').mockImplementation(() => undefined);
		let onError: ((error: Error) => void) | undefined;
		const redis = {
			on: jest.fn((_event: string, listener: (error: Error) => void) => {
				onError = listener;
			}),
		};

		logRedisErrors(redis as unknown as Redis);

		expect(redis.on).toHaveBeenCalledWith('error', expect.any(Function));
		onError?.(new Error('connect ECONNREFUSED'));
		expect(loggerError).toHaveBeenCalledWith('Redis connection error: connect ECONNREFUSED');
	});

	it('closes the Redis connection after the HTTP server and Kafka consumer stop', () => {
		const redis = {disconnect: jest.fn()};

		new GithubAuthModule(redis as unknown as Redis).onApplicationShutdown();

		expect(redis.disconnect).toHaveBeenCalledTimes(1);
	});
});
