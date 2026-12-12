import {lookup} from 'node:dns/promises';
import {BlockList, isIP} from 'node:net';
import {asPreviewError, PreviewError} from './preview-error.js';

const maxBytes = 256 * 1024;
const maxRedirects = 3;
const redirects = new Set([301, 302, 303, 307, 308]);
// Allow only web ports. Any port on a public host, such as 6379 or 22, would let previews probe that host's services. (snowykte0426, 2026-12-10T06:46:46Z)
const allowedPorts = new Set(['', '80', '443']);
function previewAddressPolicy() {
	const blocked = new BlockList();
	for (const [address, prefix] of [
		['0.0.0.0', 8],
		['10.0.0.0', 8],
		['100.64.0.0', 10],
		['127.0.0.0', 8],
		['169.254.0.0', 16],
		['172.16.0.0', 12],
		['192.0.0.0', 24],
		['192.0.2.0', 24],
		['192.88.99.0', 24],
		['192.168.0.0', 16],
		['198.18.0.0', 15],
		['198.51.100.0', 24],
		['203.0.113.0', 24],
		['224.0.0.0', 4],
		['240.0.0.0', 4],
	] as const) {
		blocked.addSubnet(address, prefix, 'ipv4');
	}

	blocked.addAddress('168.63.129.16', 'ipv4');
	const globalIpv6 = new BlockList();
	globalIpv6.addSubnet('2000::', 3, 'ipv6');
	for (const [address, prefix] of [
		['2001::', 23], ['2001:db8::', 32], ['2002::', 16], ['3ffe::', 16], ['3fff::', 20],
	] as const) {
		blocked.addSubnet(address, prefix, 'ipv6');
	}

	return {blocked, globalIpv6};
}

const {blocked, globalIpv6} = previewAddressPolicy();

function isPublicAddress(address: string): boolean {
	switch (isIP(address)) {
		case 4: {
			return !blocked.check(address, 'ipv4');
		}

		case 6: {
			return !address.includes('%') && globalIpv6.check(address, 'ipv6') && !blocked.check(address, 'ipv6');
		}

		default: {
			return false;
		}
	}
}

export function webUrl(value: string, base?: URL): URL | undefined {
	const url = URL.parse(value, base);
	return url && (url.protocol === 'https:' || url.protocol === 'http:') && url.username === '' && url.password === '' ? url : undefined;
}

async function readHtml(response: Response): Promise<string> {
	if (!response.ok) {
		throw new PreviewError('response', `http_${response.status}`);
	}

	if (response.headers.get('content-type')?.split(';', 1)[0].trim().toLowerCase() !== 'text/html') {
		throw new PreviewError('response', 'unsupported_content_type');
	}

	if (!response.body) {
		throw new PreviewError('response', 'missing_body');
	}

	if (!['identity', null].includes(response.headers.get('content-encoding'))) {
		throw new PreviewError('response', 'unsupported_content_encoding');
	}

	if (Number(response.headers.get('content-length')) > maxBytes) {
		throw new PreviewError('response', 'size_limit_exceeded');
	}

	const decoder = new TextDecoder();
	let html = '';
	let size = 0;
	for await (const chunk of response.body) {
		size += chunk.byteLength;
		if (size > maxBytes) {
			throw new PreviewError('response', 'size_limit_exceeded');
		}

		html += decoder.decode(chunk, {stream: true});
	}

	return html + decoder.decode();
}

type ResolveHost = (hostname: string) => Promise<Array<{address: string}>>;
type FetchPage = (url: URL, options: BunFetchRequestInit) => Promise<Response>;

export async function fetchPreview(
	url: string,
	resolveHost: ResolveHost = async hostname => lookup(hostname, {all: true}),
	fetchPage: FetchPage = fetch,
	signal = AbortSignal.timeout(5000),
) {
	const visit = async (pageUrl: URL | undefined, hop: number): Promise<{html: string; pageUrl: URL}> => {
		if (!pageUrl) {
			throw new PreviewError(hop === 0 ? 'url' : 'redirect', 'invalid_url');
		}

		if (hop > maxRedirects) {
			throw new PreviewError('redirect', 'redirect_limit_exceeded');
		}

		if (!allowedPorts.has(pageUrl.port)) {
			throw new PreviewError(hop === 0 ? 'url' : 'redirect', 'disallowed_port');
		}

		signal.throwIfAborted();
		const host = pageUrl.hostname.replaceAll(/^\[|\]$/gv, '');
		const addresses = isIP(host) === 0
			? await Promise.race([
				resolveHost(host),
				new Promise<never>((_resolve, reject) => {
					signal.addEventListener('abort', () => {
						reject(new PreviewError('dns', 'timeout'));
					}, {once: true});
				}),
			]).catch((error: unknown) => {
				throw asPreviewError('dns', error);
			})
			: [{address: host}];
		if (addresses.length === 0 || addresses.some(({address}) => !isPublicAddress(address))) {
			throw new PreviewError('dns', addresses.length === 0 ? 'no_addresses' : 'disallowed_address');
		}

		const pinned = new URL(pageUrl);
		const {address} = addresses[0];
		pinned.hostname = isIP(address) === 6 ? `[${address}]` : address;
		const response = await fetchPage(pinned, {
			headers: {
				host: pageUrl.host, 'user-agent': 'cowork-LinkPreview/1.0', accept: 'text/html', 'accept-encoding': 'identity',
			},
			tls: isIP(host) === 0 ? {serverName: host} : undefined,
			proxy: false, decompress: false, redirect: 'manual', signal,
		});
		if (redirects.has(response.status)) {
			const location = response.headers.get('location');
			await response.body?.cancel().catch(() => undefined);
			return visit(location === null || location === '' ? undefined : webUrl(location, pageUrl), hop + 1);
		}

		try {
			return {html: await readHtml(response), pageUrl};
		} catch (error) {
			await response.body?.cancel().catch(() => undefined);
			throw asPreviewError('response', error);
		}
	};

	return visit(webUrl(url), 0);
}
