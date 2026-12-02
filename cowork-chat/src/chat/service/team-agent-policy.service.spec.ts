import {ServiceUnavailableException} from '@nestjs/common';
import {type ProjectionReadinessService} from '../../common/kafka/projection-readiness.service.js';
import {type TeamSettingProjectionRepository} from '../repository/team-setting-projection.repository.js';
import {TeamAgentPolicyService} from './team-agent-policy.service.js';

describe('팀 에이전트 정책', () => {
	const teamId = 42;
	const isCaughtUp = jest.fn();
	const findAgentPolicy = jest.fn();
	const service = new TeamAgentPolicyService(
		{isCaughtUp} as unknown as ProjectionReadinessService,
		{findAgentPolicy} as unknown as TeamSettingProjectionRepository,
	);

	beforeEach(() => {
		isCaughtUp.mockReset().mockReturnValue(true);
		findAgentPolicy.mockReset().mockResolvedValue(null);
	});

	it('팀 설정이 없는 경우 양쪽을 허용한다', async () => {
		await expect(service.requireAllowed(teamId, 'read')).resolves.toBeUndefined();
		await expect(service.requireAllowed(teamId, 'write')).resolves.toBeUndefined();
	});

	it('다음 요청에서 변경된 쓰기 정책을 적용하되 읽기는 허용한다', async () => {
		await expect(service.requireAllowed(teamId, 'write')).resolves.toBeUndefined();

		findAgentPolicy.mockResolvedValue({agentAccessAllowed: true, agentWriteAllowed: false});

		await expect(service.requireAllowed(teamId, 'read')).resolves.toBeUndefined();
		await expect(service.requireAllowed(teamId, 'write')).rejects.toMatchObject({
			status: 403,
			response: {data: {reason: 'TEAM_AGENT_WRITE_DISABLED'}},
		});
	});

	it.each(['read', 'write'] as const)('팀 접근 차단은 %s 요청에서 쓰기 설정보다 먼저 적용한다', async operation => {
		findAgentPolicy.mockResolvedValue({agentAccessAllowed: false, agentWriteAllowed: false});

		await expect(service.requireAllowed(teamId, operation)).rejects.toMatchObject({
			status: 403,
			response: {data: {reason: 'TEAM_AGENT_ACCESS_DISABLED'}},
		});
	});

	it('동기화가 끝나지 않으면 팀 요청에 503을 응답한다', async () => {
		isCaughtUp.mockReturnValue(false);

		await expect(service.requireAllowed(teamId, 'read')).rejects.toThrow(ServiceUnavailableException);
		expect(findAgentPolicy).not.toHaveBeenCalled();
	});

	it('팀 소속이 없는 DM에는 팀 정책을 적용하지 않는다', async () => {
		isCaughtUp.mockReturnValue(false);

		await expect(service.requireAllowed(null, 'read')).resolves.toBeUndefined();
		expect(findAgentPolicy).not.toHaveBeenCalled();
	});
});
