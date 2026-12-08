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
	const siteName = clip(metadata.get('og:site_name') ?? metadata.get('twitter:site') ?? null, 300);
	const fallbackTitle = decodeHTML(documentTitle).trim();
	const title = clip(metadata.get('og:title') ?? metadata.get('twitter:title') ?? (fallbackTitle === '' ? null : fallbackTitle), 300);
	const description = clip(metadata.get('og:description') ?? metadata.get('twitter:description') ?? null, 1000);
	const imageHref = image === undefined ? null : webUrl(image, pageUrl)?.href ?? null;
	const imageUrl = imageHref !== null && imageHref.length <= 2048 ? imageHref : null;
	const color = Bun.color(metadata.get('theme-color') ?? '', 'HEX');
	return [siteName, title, description, imageUrl].some(value => value !== null)
		? {
			url, siteName, title, description, imageUrl, color,
		}
		: null;
}

// Pages control these values, and each one is stored in the message and sent to every channel member. (Sean-mn, 2026-12-08T13:56:32Z)
function clip(value: Nullable<string>, maxLength: number): Nullable<string> {
	if (value === null || value.length <= maxLength) {
		return value;
	}

	const clipped = value.slice(0, maxLength);
	return clipped.isWellFormed() ? clipped : clipped.slice(0, -1);
}
