import {LinkPreviewService} from './link-preview.service.js';

describe('LinkPreviewService', () => {
	const url = 'https://8.8.8.8/';
	const cache = {get: jest.fn(), set: jest.fn()};
	let service: LinkPreviewService;
	beforeEach(() => {
		jest.resetAllMocks();
		service = Object.assign(new LinkPreviewService({} as never), {cache});
		cache.get.mockResolvedValue(null);
		cache.set.mockResolvedValue('OK');
	});
	afterEach(() => {
		jest.restoreAllMocks();
	});

	it('같은 URL의 동시 요청을 합치고 이후 캐시에서 성공 결과를 읽는다', async () => {
		const request = jest.spyOn(globalThis, 'fetch').mockResolvedValue(new Response('<title>Title</title>', {headers: {'content-type': 'text/html'}}));
		const [first, second] = await Promise.all([service.get(url), service.get(url)]);
		expect(first).toEqual(expect.objectContaining({url, title: 'Title'}));
		expect(second).toEqual(first);
		expect(cache.set).toHaveBeenCalledWith(expect.any(String), JSON.stringify(first), 'EX', 3600);
		cache.get.mockResolvedValue(JSON.stringify(first));
		await expect(service.get(url)).resolves.toEqual(first);
		expect(request).toHaveBeenCalledTimes(1);
	});

	it('실패 결과를 짧게 캐시하고 캐시 기간 중 네트워크 요청을 생략한다', async () => {
		const request = jest.spyOn(globalThis, 'fetch').mockRejectedValue(new Error('unavailable'));
		await expect(service.get(url)).resolves.toBeNull();
		expect(cache.set).toHaveBeenCalledWith(expect.any(String), 'null', 'EX', 60);
		cache.get.mockResolvedValue('null');
		await expect(service.get(url)).resolves.toBeNull();
		expect(request).toHaveBeenCalledTimes(1);
	});
});
