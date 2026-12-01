import {MAX_TOTAL_PATCH_BYTES, toPullRequestFileStates} from './pull-request-file-state.mapper.js';

describe('toPullRequestFileStates', () => {
	const file = (filename: string, patch?: string) => ({
		filename,
		status: 'modified',
		additions: 1,
		deletions: 2,
		patch,
	});

	it('누적 patch 크기가 상한 이하이면 patch를 그대로 보낸다', () => {
		const result = toPullRequestFileStates([file('a', 'x'), file('b')]);

		expect(result).toEqual([
			{
				filename: 'a', status: 'modified', additions: 1, deletions: 2, patch: 'x',
			},
			{
				filename: 'b', status: 'modified', additions: 1, deletions: 2, patch: null,
			},
		]);
	});

	it('누적 patch 크기가 상한을 넘은 뒤 파일은 patch만 null로 보낸다', () => {
		const half = 'x'.repeat(MAX_TOTAL_PATCH_BYTES / 2);

		const result = toPullRequestFileStates([
			file('a', half),
			file('b', half),
			file('c', 'y'),
			file('d', 'z'),
		]);

		expect(result.map(state => state.patch)).toEqual([half, half, null, null]);
		expect(result[2]).toEqual({
			filename: 'c', status: 'modified', additions: 1, deletions: 2, patch: null,
		});
	});

	it('patch 크기를 UTF-8 바이트로 계산한다', () => {
		const multiByte = '가'.repeat(Math.ceil(MAX_TOTAL_PATCH_BYTES / 3) + 1);

		const result = toPullRequestFileStates([file('a', multiByte)]);

		expect(result[0].patch).toBeNull();
	});
});
