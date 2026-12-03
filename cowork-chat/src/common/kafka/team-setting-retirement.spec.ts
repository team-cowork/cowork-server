import {ConfigService} from '@nestjs/config';
import {type ProjectionDatasetRepository} from './projection-dataset.repository.js';
import {TeamSettingRetirement} from './team-setting-retirement.js';

describe('팀 설정 세대 폐기 요청', () => {
	it('브로커 전송 실패 뒤 같은 내구 요청을 다시 발행한다', async () => {
		const generation = 'd67de41e-2971-49b8-9f8d-cb04a8614489';
		const pendingTeamSettingRetirement = jest.fn().mockResolvedValue(generation);
		const datasets = {pendingTeamSettingRetirement} as unknown as ProjectionDatasetRepository;
		const transport = new TeamSettingRetirement(new ConfigService(), datasets);
		const publish = jest.fn().mockRejectedValueOnce(new Error('broker unavailable')).mockResolvedValue(undefined);
		Object.assign(transport, {publish});
		const {publishPendingRetirement} = transport as unknown as {publishPendingRetirement(): Promise<void>};
		const send = publishPendingRetirement.bind(transport);

		await expect(send()).rejects.toThrow('broker unavailable');
		await send();

		expect(pendingTeamSettingRetirement).toHaveBeenCalledTimes(2);
		expect(publish).toHaveBeenNthCalledWith(2, [{
			topic: 'chat.agent-policy-generation-retirement.command.v1',
			key: generation,
			value: JSON.stringify({datasetGeneration: generation}),
		}]);
	});
});
