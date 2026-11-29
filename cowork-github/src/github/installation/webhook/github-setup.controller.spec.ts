import {Test, type TestingModule} from '@nestjs/testing';
import {GithubAuthService} from '../../auth/github-auth.service.js';
import {REDIS_CLIENT} from '../../constants.js';
import {GithubBackfillService} from '../github-backfill.service.js';
import {TeamGithubProducer} from '../kafka/team-github.producer.js';
import {GithubSetupController} from './github-setup.controller.js';

describe('GithubSetupController', () => {
	let controller: GithubSetupController;
	let authService: {
		getInstallationAccountLogin: jest.Mock;
		cacheInstallation: jest.Mock;
		canUserAccessInstallation: jest.Mock;
	};
	let producer: {send: jest.Mock};
	let backfillService: {enqueue: jest.Mock};
	let redis: {incr: jest.Mock};

	beforeEach(async () => {
		authService = {
			getInstallationAccountLogin: jest.fn(),
			cacheInstallation: jest.fn(),
			canUserAccessInstallation: jest.fn().mockResolvedValue(true),
		};
		producer = {send: jest.fn()};
		backfillService = {enqueue: jest.fn().mockResolvedValue(undefined)};
		redis = {incr: jest.fn().mockResolvedValue(5)};

		const module: TestingModule = await Test.createTestingModule({
			controllers: [GithubSetupController],
			providers: [
				{provide: GithubAuthService, useValue: authService},
				{provide: TeamGithubProducer, useValue: producer},
				{provide: GithubBackfillService, useValue: backfillService},
				{provide: REDIS_CLIENT, useValue: redis},
			],
		}).compile();

		controller = module.get<GithubSetupController>(GithubSetupController);
	});

	it('installation_id가 없으면 에러 안내 페이지를 반환한다', async () => {
		const result = await controller.handle('', 'install');

		expect(result).toContain('설치 정보를 확인할 수 없습니다');
		expect(authService.getInstallationAccountLogin).not.toHaveBeenCalled();
	});

	it.each(['0', '-1'])('installation_id가 %s이면 에러 안내 페이지를 반환한다', async installationId => {
		const result = await controller.handle(installationId, 'install');

		expect(result).toContain('설치 정보를 확인할 수 없습니다');
		expect(authService.getInstallationAccountLogin).not.toHaveBeenCalled();
	});

	it('setup_action이 delete면 해제 안내 페이지를 반환하고 이벤트를 발행하지 않는다', async () => {
		const result = await controller.handle('42', 'delete');

		expect(result).toContain('연동이 해제되었습니다');
		expect(producer.send).not.toHaveBeenCalled();
	});

	it('state가 있고 사용자가 설치에 접근할 수 있으면 team.github.connected 이벤트를 발행한다', async () => {
		authService.getInstallationAccountLogin.mockResolvedValue('my-org');

		const result = await controller.handle('42', 'install', 'team-state', 'user-code');

		expect(result).toContain('연동이 완료되었습니다');
		expect(authService.canUserAccessInstallation).toHaveBeenCalledWith('user-code', 42);
		expect(redis.incr).toHaveBeenCalledWith('github:installation:revision:42');
		expect(producer.send).toHaveBeenCalledWith('team.github.connected', {
			state: 'team-state',
			installationId: 42,
			orgLogin: 'my-org',
			revision: 5,
		});
		expect(backfillService.enqueue).toHaveBeenCalledWith({type: 'ORG_REPOSITORIES', installationId: 42, owner: 'my-org'});
		expect(authService.cacheInstallation.mock.invocationCallOrder[0])
			.toBeLessThan(backfillService.enqueue.mock.invocationCallOrder[0]);
	});

	it('사용자가 설치에 접근할 수 없으면 이벤트를 발행하지 않는다', async () => {
		authService.getInstallationAccountLogin.mockResolvedValue('other-org');
		authService.canUserAccessInstallation.mockResolvedValue(false);

		const result = await controller.handle('42', 'install', 'team-state', 'user-code');

		expect(result).toContain('cowork 팀과 연결하지 않았습니다');
		expect(redis.incr).not.toHaveBeenCalled();
		expect(producer.send).not.toHaveBeenCalled();
		expect(backfillService.enqueue).not.toHaveBeenCalled();
	});

	it('code가 없으면 설치 접근을 확인하지 않고 이벤트를 발행하지 않는다', async () => {
		authService.getInstallationAccountLogin.mockResolvedValue('my-org');

		const result = await controller.handle('42', 'install', 'team-state');

		expect(result).toContain('cowork 팀과 연결하지 않았습니다');
		expect(authService.canUserAccessInstallation).not.toHaveBeenCalled();
		expect(producer.send).not.toHaveBeenCalled();
	});

	it('state가 없으면 이벤트를 발행하지 않고 연결 실패 안내 페이지를 반환한다', async () => {
		authService.getInstallationAccountLogin.mockResolvedValue('my-org');

		const result = await controller.handle('42', 'install');

		expect(producer.send).not.toHaveBeenCalled();
		expect(backfillService.enqueue).not.toHaveBeenCalled();
		expect(authService.cacheInstallation).toHaveBeenCalledWith('my-org', 42);
		expect(result).toContain('cowork 팀과 연결하지 못했습니다');
	});

	it('계정 조회 실패 시 에러 안내 페이지를 반환한다', async () => {
		authService.getInstallationAccountLogin.mockRejectedValue(
			new Error('boom'),
		);

		const result = await controller.handle('42', 'install', 'team-state');

		expect(result).toContain('오류가 발생했습니다');
	});
});
