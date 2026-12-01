import {Buffer} from 'node:buffer';
import type {ConfigService} from '@nestjs/config';
import {AppConfigService} from './app-config.service.js';
import {envName} from './env-name.js';

describe('AppConfigService', () => {
	const values: Record<string, string> = {
		[envName.kafkaSecurityProtocol]: 'PLAINTEXT',
		[envName.kafkaBootstrapServers]: 'kafka:9092',
		[envName.githubPrivateKey]: Buffer.from('private-key').toString('base64'),
	};
	let configService: {get: jest.Mock; getOrThrow: jest.Mock};
	let service: AppConfigService;

	beforeEach(() => {
		configService = {
			get: jest.fn((key: string) => values[key]),
			getOrThrow: jest.fn((key: string) => values[key]),
		};
		service = new AppConfigService(configService as unknown as ConfigService);
	});

	it('Kafka 클라이언트 설정은 한 번만 만든다', () => {
		const first = service.kafkaClientConfig;

		expect(service.kafkaClientConfig).toBe(first);
		expect(first.brokers).toEqual(['kafka:9092']);
		expect(configService.getOrThrow.mock.calls.filter(([key]) => key === envName.kafkaSecurityProtocol)).toHaveLength(1);
	});

	it('GitHub private key는 한 번만 디코딩한다', () => {
		expect(service.githubPrivateKey).toBe('private-key');
		expect(service.githubPrivateKey).toBe('private-key');
		expect(configService.getOrThrow.mock.calls.filter(([key]) => key === envName.githubPrivateKey)).toHaveLength(1);
	});
});
