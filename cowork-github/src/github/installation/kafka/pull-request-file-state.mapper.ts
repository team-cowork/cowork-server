import {Buffer} from 'node:buffer';
import {type PullRequestFile} from '../../pull-request/client/pull-request-api.client.js';
import {type PullRequestFileState} from './event/pull-request-state.js';

// Kafka 메시지 기본 상한(약 1 MiB)을 넘지 않도록 patch 전문 누적 크기를 제한한다.
export const MAX_TOTAL_PATCH_BYTES = 512 * 1024;

export function toPullRequestFileStates(files: PullRequestFile[]): PullRequestFileState[] {
	let totalPatchBytes = 0;
	let hasExceededLimit = false;
	return files.map(file => {
		let patch = file.patch ?? null;
		if (patch !== null) {
			totalPatchBytes += Buffer.byteLength(patch, 'utf8');
			hasExceededLimit ||= totalPatchBytes > MAX_TOTAL_PATCH_BYTES;
			if (hasExceededLimit) {
				patch = null;
			}
		}

		return {
			filename: file.filename,
			status: file.status,
			additions: file.additions,
			deletions: file.deletions,
			patch,
		};
	});
}
