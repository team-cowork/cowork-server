import {fetchPreview} from './fetch-preview.js';

describe('fetchPreview', () => {
	const resolveHost = jest.fn();
	const fetchPage = jest.fn<Promise<Response>, [URL, BunFetchRequestInit]>();
	beforeEach(() => {
		jest.resetAllMocks();
		resolveHost.mockResolvedValue([{address: '8.8.8.8'}]);
	});

	it.each([
		'127.0.0.1',
		'10.1.2.3',
		'192.168.1.1',
		'172.16.0.1',
		'169.254.169.254',
		'100.100.100.200',
		'168.63.129.16',
		'0.0.0.0',
		'::1',
		'fc00::1',
		'fd00:ec2::254',
		'fe80::1',
		'::ffff:192.168.1.1',
		'64:ff9b::a9fe:a9fe',
		'2002:7f00:1::1',
	])('DNS 결과 하나라도 공개 주소가 아니면 연결하지 않는다 (%s)', async address => {
		resolveHost.mockResolvedValue([{address: '8.8.8.8'}, {address}]);
		await expect(fetchPreview('https://example.test/', resolveHost, fetchPage)).rejects.toThrow();
		expect(fetchPage).not.toHaveBeenCalled();
	});

	it.each(['file:///index.html', 'ftp://example.test/file', 'http://[::1]/', 'http://127.1/'])('차단 URL은 연결 전에 거부한다 (%s)', async url => {
		await expect(fetchPreview(url, resolveHost, fetchPage)).rejects.toThrow();
		expect(fetchPage).not.toHaveBeenCalled();
	});

	it.each(['https://example.test:6379/', 'https://example.test:22/', 'http://8.8.8.8:8080/'])('웹 포트가 아닌 URL은 연결 전에 거부한다 (%s)', async url => {
		await expect(fetchPreview(url, resolveHost, fetchPage)).rejects.toMatchObject({stage: 'url', message: 'disallowed_port'});
		expect(resolveHost).not.toHaveBeenCalled();
		expect(fetchPage).not.toHaveBeenCalled();
	});

	it('리다이렉트 목적지가 웹 포트가 아니면 따르지 않는다', async () => {
		fetchPage.mockResolvedValue(new Response(null, {status: 302, headers: {location: 'https://next.test:6379/'}}));
		await expect(fetchPreview('https://example.test/start', resolveHost, fetchPage)).rejects.toMatchObject({stage: 'redirect', message: 'disallowed_port'});
		expect(fetchPage).toHaveBeenCalledTimes(1);
	});

	it('리다이렉트 목적지의 DNS를 다시 확인하고 차단 주소에는 연결하지 않는다', async () => {
		resolveHost.mockResolvedValueOnce([{address: '8.8.8.8'}]).mockResolvedValueOnce([{address: '169.254.169.254'}]);
		fetchPage.mockResolvedValue(new Response(null, {status: 302, headers: {location: 'https://next.test/metadata'}}));
		await expect(fetchPreview('https://example.test/start', resolveHost, fetchPage)).rejects.toMatchObject({stage: 'dns', message: 'disallowed_address'});
		expect(fetchPage).toHaveBeenCalledTimes(1);
		expect(resolveHost).toHaveBeenNthCalledWith(2, 'next.test');
	});

	it('확인한 IPv6 주소로 연결하며 호스트와 TLS 이름은 원래대로 보낸다', async () => {
		resolveHost.mockResolvedValue([{address: '2606:4700:4700::1111'}]);
		fetchPage.mockResolvedValue(new Response('<title>x</title>', {headers: {'content-type': 'text/html; charset=utf-8'}}));
		await expect(fetchPreview('https://example.test/a?q=v', resolveHost, fetchPage)).resolves.toEqual({
			html: '<title>x</title>', pageUrl: new URL('https://example.test/a?q=v'),
		});
		const [destination, options] = fetchPage.mock.calls[0];
		expect(destination.href).toBe('https://[2606:4700:4700::1111]/a?q=v');
		expect(options).toMatchObject({
			headers: {host: 'example.test', 'user-agent': 'cowork-LinkPreview/1.0'},
			tls: {serverName: 'example.test'}, redirect: 'manual', proxy: false,
		});
	});

	it('세 번까지만 리다이렉트를 따른다', async () => {
		fetchPage.mockImplementation(async () => new Response(null, {status: 307, headers: {location: '/again'}}));
		await expect(fetchPreview('https://example.test/start', resolveHost, fetchPage)).rejects.toMatchObject({stage: 'redirect', message: 'redirect_limit_exceeded'});
		expect(fetchPage).toHaveBeenCalledTimes(4);
	});

	it.each([
		[new Response('image', {headers: {'content-type': 'image/png'}}), 'unsupported_content_type'],
		[new Response(null, {headers: {'content-type': 'text/html'}}), 'missing_body'],
		[new Response('html', {headers: {'content-type': 'text/html', 'content-encoding': 'gzip'}}), 'unsupported_content_encoding'],
		[new Response('html', {headers: {'content-type': 'text/html', 'content-length': '300000'}}), 'size_limit_exceeded'],
		[new Response('x'.repeat((256 * 1024) + 1), {headers: {'content-type': 'text/html'}}), 'size_limit_exceeded'],
	] as const)('미리보기에서 제외한 응답의 원인을 구별한다 (%s, %s)', async (response, reason) => {
		fetchPage.mockResolvedValue(response);
		await expect(fetchPreview('https://example.test/', resolveHost, fetchPage)).rejects.toMatchObject({stage: 'response', message: reason});
	});

	it('DNS 조회 오류에서 주소가 포함된 예외 메시지 대신 시스템 코드를 보존한다', async () => {
		resolveHost.mockRejectedValueOnce(Object.assign(new Error('resolver details'), {code: 'ENOTFOUND'}));
		await expect(fetchPreview('https://example.test/', resolveHost, fetchPage)).rejects.toMatchObject({stage: 'dns', message: 'ENOTFOUND'});
	});

	it('응답 본문 정리에 실패해도 HTTP 오류 상태를 보존한다', async () => {
		const body = new ReadableStream<Uint8Array>({
			cancel() {
				throw new Error('body cleanup failed');
			},
		});
		fetchPage.mockResolvedValue(new Response(body, {status: 503}));
		await expect(fetchPreview('https://example.test/', resolveHost, fetchPage)).rejects.toMatchObject({stage: 'response', message: 'http_503'});
	});

	it('DNS 대기가 만료되면 연결을 시작하지 않는다', async () => {
		const controller = new AbortController();
		resolveHost.mockReturnValue(Promise.withResolvers<void>().promise);
		const result = fetchPreview('https://example.test/', resolveHost, fetchPage, controller.signal);
		controller.abort();
		await expect(result).rejects.toMatchObject({stage: 'dns', message: 'timeout'});
		expect(fetchPage).not.toHaveBeenCalled();
	});
});
