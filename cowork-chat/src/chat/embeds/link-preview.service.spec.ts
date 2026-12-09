import {createHash} from 'node:crypto';
import {Logger} from '@nestjs/common';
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
		const warn = jest.spyOn(Logger.prototype, 'warn');
		const request = jest.spyOn(globalThis, 'fetch').mockResolvedValue(new Response('<title>Title</title>', {headers: {'content-type': 'text/html'}}));
		const [first, second] = await Promise.all([service.get(url, 'one'), service.get(url, 'two')]);
		expect(first).toEqual(expect.objectContaining({url, title: 'Title'}));
		expect(second).toEqual(first);
		expect(cache.set).toHaveBeenCalledWith(expect.any(String), JSON.stringify(first), 'EX', 3600);
		cache.get.mockResolvedValue(JSON.stringify(first));
		await expect(service.get(url, 'three')).resolves.toEqual(first);
		expect(request).toHaveBeenCalledTimes(1);
		expect(warn).not.toHaveBeenCalled();
	});

	it('공유한 요청의 실패와 캐시 적중을 메시지별로 기록하고 원본 URL과 예외 본문은 숨긴다', async () => {
		const link = url + 'private?token=secret#fragment';
		const error = new TypeError(`fetch failed: ${link}`, {cause: Object.assign(new Error(link), {code: 'ECONNRESET'})});
		const request = jest.spyOn(globalThis, 'fetch').mockRejectedValue(error);
		const warn = jest.spyOn(Logger.prototype, 'warn').mockImplementation(() => undefined);
		const context = {message: 'Link preview unavailable', host: '8.8.8.8', urlHash: createHash('sha256').update(link).digest('hex')};
		await expect(Promise.all([service.get(link, 'one'), service.get(link, 'two')])).resolves.toEqual([null, null]);
		for (const messageId of ['one', 'two']) {
			expect(warn).toHaveBeenCalledWith({
				...context, messageId, stage: 'request', reason: 'ECONNRESET',
			});
		}

		expect(cache.set).toHaveBeenCalledWith(expect.any(String), 'null', 'EX', 60);
		cache.get.mockResolvedValue('null');
		await expect(service.get(link, 'three')).resolves.toBeNull();
		expect(warn).toHaveBeenCalledWith({
			...context, messageId: 'three', stage: 'cache', reason: 'cached_failure',
		});
		expect(warn).toHaveBeenCalledTimes(3);
		expect(request).toHaveBeenCalledTimes(1);
	});

	it('정상 HTML에 카드 정보가 없는 경우와 HTTP 오류를 구별한다', async () => {
		const warn = jest.spyOn(Logger.prototype, 'warn').mockImplementation(() => undefined);
		const request = jest.spyOn(globalThis, 'fetch');
		request.mockResolvedValueOnce(new Response('<html></html>', {headers: {'content-type': 'text/html'}}));
		await expect(service.get(url, 'empty')).resolves.toBeNull();
		expect(warn).toHaveBeenCalledWith(expect.objectContaining({messageId: 'empty', stage: 'metadata', reason: 'no_metadata'}));

		request.mockResolvedValueOnce(new Response(null, {status: 403}));
		await expect(service.get(url, 'denied')).resolves.toBeNull();
		expect(warn).toHaveBeenCalledWith(expect.objectContaining({messageId: 'denied', stage: 'response', reason: 'http_403'}));
	});
});
