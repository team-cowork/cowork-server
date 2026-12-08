import {extractPreviewUrls, parsePreview} from './preview-metadata.js';

describe('extractPreviewUrls', () => {
	it('코드와 꺾쇠 URL은 건너뛰고 중복 없는 앞의 다섯 링크를 유지한다', () => {
		const content = [
			'<https://hidden.test> `https://inline.test` ``a ` https://nested.test``',
			'```ts',
			'https://code.test',
			'```',
			'~~~',
			'https://tilde.test',
			'~~~',
			'https://one.test/a, https://one.test/a [링크](https://two.test)',
			'https://three.test https://four.test https://five.test https://six.test',
		].join('\n');
		expect(extractPreviewUrls(content)).toEqual([
			'https://one.test/a', 'https://two.test/', 'https://three.test/', 'https://four.test/', 'https://five.test/',
		]);
	});

	it('닫히지 않은 코드 블록도 건너뛴다', () => {
		expect(extractPreviewUrls('https://one.test\n\n```\nhttps://hidden.test')).toEqual(['https://one.test/']);
	});
});

describe('parsePreview', () => {
	const url = 'https://example.com/link';
	const page = new URL('https://destination.test/news/story');
	it('Open Graph를 우선하고 문자 참조와 상대 이미지 주소 및 대표 색을 정규화한다', () => {
		const html = `<title>Fallback</title><meta content="Twitter" name="twitter:title">
			<!-- <meta property="og:title" content="Comment"> -->
			<meta content="News &amp; More" property="og:site_name">
			<meta property="og:title" content="A &gt; B"><meta property="og:description" content="Details">
			<meta property="og:image" content="../card.png"><meta name="theme-color" content="#abc">`;
		expect(parsePreview(url, page, html)).toEqual({
			url, siteName: 'News & More', title: 'A > B', description: 'Details', imageUrl: 'https://destination.test/card.png', color: '#AABBCC',
		});
	});

	it('Twitter 카드의 값을 읽고 유효하지 않은 색을 비운다', () => {
		const html = `<title>Fallback</title><meta name="twitter:site" content="@cowork">
			<meta name="twitter:title" content="Twitter"><meta name="twitter:description" content="Summary">
			<meta name="twitter:image" content="/pic"><meta name="theme-color" content="invalid">`;
		expect(parsePreview(url, page, html)).toEqual({
			url, siteName: '@cowork', title: 'Twitter', description: 'Summary', imageUrl: 'https://destination.test/pic', color: null,
		});
	});

	it('긴 텍스트는 잘라내고 긴 이미지 주소는 제외한다', () => {
		const html = `<meta property="og:site_name" content="${'s'.repeat(400)}">
			<meta property="og:title" content="${'t'.repeat(299)}😀">
			<meta property="og:description" content="${'d'.repeat(2000)}">
			<meta property="og:image" content="https://img.test/${'i'.repeat(2048)}">`;
		expect(parsePreview(url, page, html)).toEqual({
			url, siteName: 's'.repeat(300), title: 't'.repeat(299), description: 'd'.repeat(1000), imageUrl: null, color: null,
		});
	});

	it('HTML 제목으로 대체하고 웹 주소가 아닌 이미지는 제외한다', () => {
		expect(parsePreview(url, page, '<title> A &amp; B </title><svg><title>Icon</title></svg><meta property="og:image" content="file:///x">')).toEqual({
			url, siteName: null, title: 'A & B', description: null, imageUrl: null, color: null,
		});
		expect(parsePreview(url, page, '<script>"<title>fake</title>"</script>')).toBeNull();
	});
});
