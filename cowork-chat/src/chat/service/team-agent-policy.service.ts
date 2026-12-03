import {ForbiddenException, Injectable as injectable, ServiceUnavailableException} from '@nestjs/common';
import {ProjectionReadinessService} from '../../common/kafka/projection-readiness.service.js';
import {TeamSettingProjectionRepository} from '../repository/team-setting-projection.repository.js';
import {type Nullable} from '../../common/type/nullable.js';

@injectable()
export class TeamAgentPolicyService {
	constructor(
		private readonly readiness: ProjectionReadinessService,
		private readonly repository: TeamSettingProjectionRepository,
	) {}

	async requireAllowed(teamId: Nullable<number>, operation: 'read' | 'write'): Promise<void> {
		if (teamId === null) {
			return;
		}

		const result = await this.readiness.readCaughtUpDataset(
			'teamSetting', async () => this.repository.findAgentPolicy(teamId),
		);
		if (result === undefined) {
			throw new ServiceUnavailableException('팀 설정을 동기화하고 있습니다.');
		}

		const policy = result.value;
		if (policy?.agentAccessAllowed === false) {
			throw new ForbiddenException({
				message: '이 팀은 에이전트 접근을 허용하지 않습니다.',
				data: {reason: 'TEAM_AGENT_ACCESS_DISABLED'},
			});
		}

		if (operation === 'write' && policy?.agentWriteAllowed === false) {
			throw new ForbiddenException({
				message: '이 팀은 에이전트 메시지 전송을 허용하지 않습니다.',
				data: {reason: 'TEAM_AGENT_WRITE_DISABLED'},
			});
		}
	}
}
