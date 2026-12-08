import {decodeHTML, decodeHTMLAttribute} from 'entities';
import {type Nullable} from '../../common/type/nullable.js';
import {type Embed} from '../schema/message.schema.js';
import {webUrl} from './fetch-preview.js';

export function extractPreviewUrls(content: string): string[] {
	if (!/https?:\/\//iv.test(content)) {
		return [];
	}

	const urls = new Set<string>();
	Bun.markdown.render(content.replaceAll(/<https?:\/\/[^\s<>]+>/giv, ' '), {
		link(_text, {href}) {
			if (urls.size < 5) {
				const url = webUrl(href);
				if (url) {
					urls.add(url.href);
				}
			}

			return '';
		},
	}, {autolinks: {url: true, www: false, email: false}});
	return [...urls];
}

export function parsePreview(url: string, pageUrl: URL, html: string): Nullable<Embed> {
	const metadata = new Map<string, string>();
	let documentTitle = '';
	let isReadingTitle = false;
	new HTMLRewriter()
		.on('meta', {
			element(element) {
				const key = (element.getAttribute('property') ?? element.getAttribute('name') ?? '').toLowerCase();
				const value = decodeHTMLAttribute(element.getAttribute('content') ?? '').trim();
				if (value !== '' && !metadata.has(key) && (key === 'theme-color' || key.startsWith('og:') || key.startsWith('twitter:'))) {
					metadata.set(key, value);
				}
			},
		})
		.on('title', {
			element(element) {
				isReadingTitle = documentTitle.trim() === '' && element.namespaceURI === 'http://www.w3.org/1999/xhtml';
			},
			text(chunk) {
				if (isReadingTitle) {
					documentTitle += chunk.text;
				}
			},
		})
		.transform(html);
	const image = metadata.get('og:image') ?? metadata.get('twitter:image') ?? metadata.get('twitter:image:src');
	const siteName = metadata.get('og:site_name') ?? metadata.get('twitter:site') ?? null;
	const fallbackTitle = decodeHTML(documentTitle).trim();
	const title = metadata.get('og:title') ?? metadata.get('twitter:title') ?? (fallbackTitle === '' ? null : fallbackTitle);
	const description = metadata.get('og:description') ?? metadata.get('twitter:description') ?? null;
	const imageUrl = image === undefined ? null : webUrl(image, pageUrl)?.href ?? null;
	const color = Bun.color(metadata.get('theme-color') ?? '', 'HEX');
	return [siteName, title, description, imageUrl].some(value => value !== null)
		? {
			url, siteName, title, description, imageUrl, color,
		}
		: null;
}
