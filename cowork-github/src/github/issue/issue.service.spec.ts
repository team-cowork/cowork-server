import {AxiosError} from 'axios';
import {Test, type TestingModule} from '@nestjs/testing';
import {githubField} from '../github-field.js';
import {AppConfigService} from '../../config/app-config.service.js';
import {GithubApiClient} from '../client/github-api.client.js';
import {type CreateIssueDto} from '../dto/create-issue.dto.js';
import {GithubClientError} from '../github.errors.js';
import {IssueCreationHistory} from './issue-creation-history.js';
import {IssueService} from './issue.service.js';
import {LabelService} from './label.service.js';

describe('IssueService', () => {
	let service: IssueService;
	let apiClient: {
		findCreatedIssue: jest.Mock;
		createIssue: jest.Mock;
		searchOpenIssuesByTitle: jest.Mock;
		addLabelsToIssue: jest.Mock;
	};
	let history: {get: jest.Mock; reserve: jest.Mock; save: jest.Mock; release: jest.Mock};
	let labelService: {resolveLabels: jest.Mock; ensureLabelsExist: jest.Mock};

	const dto: CreateIssueDto = {
		owner: 'team-cowork',
		repo: 'cowork-github',
		title: 'Issue title',
	};

	const createdIssue = {
		number: 1,
		[githubField.htmlUrl]: 'https://github.com/team-cowork/cowork-github/issues/1',
	};

	const existingIssue = {
		number: 7,
		[githubField.htmlUrl]: 'https://github.com/team-cowork/cowork-github/issues/7',
		title: 'Issue title',
		labels: [],
	};

	const resolvedLabels = ['help wanted:도움 필요'];

	beforeEach(async () => {
		history = {
			get: jest.fn(), reserve: jest.fn(), save: jest.fn(), release: jest.fn(),
		};
		apiClient = {
			findCreatedIssue: jest.fn(),
			createIssue: jest.fn().mockResolvedValue(createdIssue),
			searchOpenIssuesByTitle: jest.fn().mockResolvedValue([]),
			addLabelsToIssue: jest.fn().mockResolvedValue(undefined),
		};
		labelService = {
			resolveLabels: jest.fn().mockReturnValue(resolvedLabels),
			ensureLabelsExist: jest.fn().mockResolvedValue(undefined),
		};

		const module: TestingModule = await Test.createTestingModule({
			providers: [
				IssueService,
				{provide: IssueCreationHistory, useValue: history},
				{provide: AppConfigService, useValue: {githubIssueMaxRetries: 3}},
				{provide: GithubApiClient, useValue: apiClient},
				{provide: LabelService, useValue: labelService},
			],
		}).compile();

		service = module.get<IssueService>(IssueService);
		jest.spyOn(service as any, 'sleep').mockResolvedValue(undefined);
	});

	it('같은 명령이 다시 전달되면 저장한 결과를 반환한다', async () => {
		const command = 'github.issue.create:0:5';
		const result = {issueUrl: createdIssue.html_url, issueNumber: createdIssue.number};
		history.reserve.mockResolvedValue({marker: '<!-- marker -->', reservedAt: Date.now()});
		apiClient.createIssue.mockImplementationOnce(async (_dto: CreateIssueDto, prepareBody: () => Promise<string>) => {
			expect(await prepareBody()).toBe('<!-- marker -->');
			return createdIssue;
		});
		await expect(service.createIssue(dto, command)).resolves.toEqual(result);
		expect(history.save).toHaveBeenCalledWith(command, result);

		history.get.mockResolvedValue(result);
		await expect(service.createIssue(dto, command)).resolves.toEqual(result);
		expect(apiClient.searchOpenIssuesByTitle).toHaveBeenCalledTimes(1);
		expect(apiClient.createIssue).toHaveBeenCalledTimes(1);
	});

	it('생성 직후 재시작하면 본문의 명령 마커로 이슈를 복구한다', async () => {
		history.get.mockResolvedValue({marker: '<!-- marker -->', reservedAt: Date.now()});
		apiClient.findCreatedIssue.mockResolvedValue(createdIssue);

		await expect(service.createIssue(dto, 'command')).resolves.toEqual({
			issueUrl: createdIssue.html_url, issueNumber: createdIssue.number,
		});
		expect(apiClient.findCreatedIssue).toHaveBeenCalledWith(dto, '<!-- marker -->', expect.any(String));
		expect(apiClient.createIssue).not.toHaveBeenCalled();
	});

	it.each(['ENOTFOUND', 'EAI_AGAIN', 'ECONNREFUSED'])('연결 전 오류 %s가 발생하면 예약을 해제하고 재시도한다', async code => {
		const reservation = {marker: 'marker', reservedAt: Date.now()};
		history.reserve.mockResolvedValue(reservation);
		apiClient.createIssue.mockImplementationOnce(async (_dto: CreateIssueDto, prepareBody: () => Promise<string>) => {
			await prepareBody();
			throw new AxiosError('connection failed', code);
		});

		await expect(service.createIssue(dto, 'command')).resolves.toEqual({
			issueNumber: createdIssue.number, issueUrl: createdIssue.html_url,
		});
		expect(history.release).toHaveBeenCalledWith('command', reservation);
		expect(apiClient.createIssue).toHaveBeenCalledTimes(2);
	});

	it('POST 응답이 끊기면 예약을 유지하고 기존 이슈를 조회한다', async () => {
		const reservation = {marker: 'marker', reservedAt: Date.now()};
		history.reserve.mockResolvedValue(reservation);
		history.get.mockResolvedValueOnce(undefined).mockResolvedValue(reservation);
		apiClient.createIssue.mockImplementationOnce(async (_dto: CreateIssueDto, prepareBody: () => Promise<string>) => {
			await prepareBody();
			throw new AxiosError('response lost', 'ECONNRESET');
		});
		apiClient.findCreatedIssue.mockResolvedValue(createdIssue);

		await expect(service.createIssue(dto, 'command')).resolves.toMatchObject({issueNumber: createdIssue.number});
		expect(history.release).not.toHaveBeenCalled();
		expect(apiClient.createIssue).toHaveBeenCalledTimes(1);
	});

	it('진행 중인 요청의 결과가 없으면 다시 생성하지 않는다', async () => {
		history.get.mockResolvedValue({marker: 'marker', reservedAt: Date.now()});
		await expect(service.createIssue(dto, 'command')).rejects.toThrow('Cannot confirm');
		expect(apiClient.createIssue).not.toHaveBeenCalled();
	});

	it('오래된 요청의 결과를 확인할 수 없으면 채팅에 전달할 오류를 반환한다', async () => {
		history.get.mockResolvedValue({marker: 'marker', reservedAt: 0});
		await expect(service.createIssue(dto, 'command')).rejects.toThrow('GitHub에서 확인');
		expect(apiClient.createIssue).not.toHaveBeenCalled();
	});

	it('정상 처리 시 라벨을 해석하고 이슈를 생성한 뒤 issueUrl과 issueNumber를 반환한다', async () => {
		const result = await service.createIssue(dto);

		expect(labelService.resolveLabels).toHaveBeenCalledWith(dto);
		expect(labelService.ensureLabelsExist).toHaveBeenCalledWith(
			dto,
			resolvedLabels,
		);
		expect(apiClient.searchOpenIssuesByTitle).toHaveBeenCalledWith(dto);
		expect(apiClient.createIssue).toHaveBeenCalledWith({
			...dto,
			labels: resolvedLabels,
		}, undefined);
		expect(result).toEqual({
			issueUrl: 'https://github.com/team-cowork/cowork-github/issues/1',
			issueNumber: 1,
		});
	});

	it('resolveLabels가 help wanted:도움 필요을 반환해도 이슈 API에 labels가 전달된다', async () => {
		labelService.resolveLabels.mockReturnValue(['help wanted:도움 필요']);

		await service.createIssue(dto);

		expect(apiClient.createIssue).toHaveBeenCalledWith({
			...dto,
			labels: ['help wanted:도움 필요'],
		}, undefined);
	});

	it('기존 이슈가 있으면 새 이슈를 만들지 않고 라벨만 추가한 뒤 기존 이슈 정보를 반환한다', async () => {
		apiClient.searchOpenIssuesByTitle.mockResolvedValue([existingIssue]);

		const result = await service.createIssue(dto);

		expect(apiClient.addLabelsToIssue).toHaveBeenCalledWith(
			dto,
			7,
			resolvedLabels,
		);
		expect(apiClient.createIssue).not.toHaveBeenCalled();
		expect(result).toEqual({
			issueUrl: 'https://github.com/team-cowork/cowork-github/issues/7',
			issueNumber: 7,
		});
	});

	it('기존 이슈가 이미 라벨을 가지고 있으면 중복 라벨 추가를 건너뛴다', async () => {
		apiClient.searchOpenIssuesByTitle.mockResolvedValue([
			{...existingIssue, labels: [{name: 'help wanted:도움 필요'}]},
		]);
		labelService.resolveLabels.mockReturnValue([
			'help wanted:도움 필요',
			'bug:버그',
		]);

		await service.createIssue(dto);

		expect(apiClient.addLabelsToIssue).toHaveBeenCalledWith(dto, 7, [
			'bug:버그',
		]);
		expect(apiClient.createIssue).not.toHaveBeenCalled();
	});

	it('기존 이슈의 라벨이 모두 이미 있으면 addLabelsToIssue를 호출하지 않는다', async () => {
		apiClient.searchOpenIssuesByTitle.mockResolvedValue([
			{...existingIssue, labels: [{name: 'help wanted:도움 필요'}]},
		]);
		labelService.resolveLabels.mockReturnValue(['help wanted:도움 필요']);

		await service.createIssue(dto);

		expect(apiClient.addLabelsToIssue).not.toHaveBeenCalled();
		expect(apiClient.createIssue).not.toHaveBeenCalled();
	});

	it('일시적 오류 발생 시 성공할 때까지 재시도하고 결과를 반환한다', async () => {
		apiClient.searchOpenIssuesByTitle
			.mockRejectedValueOnce(new Error('temporary error'))
			.mockRejectedValueOnce(new Error('temporary error'))
			.mockResolvedValueOnce([]);

		const result = await service.createIssue(dto);

		expect(apiClient.searchOpenIssuesByTitle).toHaveBeenCalledTimes(3);
		expect(apiClient.createIssue).toHaveBeenCalledTimes(1);
		expect(result.issueNumber).toBe(1);
	});

	it('GithubClientError는 재시도 없이 즉시 던진다', async () => {
		const error = new GithubClientError('invalid request', 422);
		apiClient.searchOpenIssuesByTitle.mockRejectedValue(error);

		await expect(service.createIssue(dto)).rejects.toThrow(error);
		expect(apiClient.searchOpenIssuesByTitle).toHaveBeenCalledTimes(1);
		expect(apiClient.createIssue).not.toHaveBeenCalled();
	});

	it('최대 재시도 횟수 초과 시 마지막 에러를 던진다', async () => {
		const error = new Error('persistent server error');
		apiClient.searchOpenIssuesByTitle.mockRejectedValue(error);

		await expect(service.createIssue(dto)).rejects.toThrow(error);
		expect(apiClient.searchOpenIssuesByTitle).toHaveBeenCalledTimes(3);
	});

	it('재시도 사이에 지수 백오프를 적용한다', async () => {
		const sleepSpy = jest.spyOn(service as any, 'sleep');
		apiClient.searchOpenIssuesByTitle
			.mockRejectedValueOnce(new Error('fail'))
			.mockRejectedValueOnce(new Error('fail'))
			.mockResolvedValueOnce([]);

		await service.createIssue(dto);

		expect(sleepSpy).toHaveBeenNthCalledWith(1, 1000);
		expect(sleepSpy).toHaveBeenNthCalledWith(2, 2000);
	});
});
