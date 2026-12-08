// PR 파일 목록은 patch 본문까지 담아 크므로 만료시킨다. 만료 뒤의 webhook은 파일 목록을 다시 조회해 채운다.
export const PULL_REQUEST_FILES_TTL_SECONDS = 7 * 24 * 60 * 60;
// 명령 토픽 보존(7일)에 활성 세그먼트가 닫히기까지의 최대 7일을 더해, 재전달될 수 있는 동안 이력을 남긴다.
export const ISSUE_COMMAND_HISTORY_TTL_SECONDS = 14 * 24 * 60 * 60;

export const SET_GITHUB_CACHE_VALUE_IF_MATCHES = `
if redis.call('GET', KEYS[1]) ~= ARGV[1] then
    return 0
end
redis.call('SET', KEYS[1], ARGV[2], 'EX', ARGV[3])
return 1
`;

export const githubCacheKeys = {
	// GitHub login은 대소문자를 구분하지 않아, 설치 이벤트와 API 호출의 owner 표기가 달라도 같은 키를 쓴다.
	installation: (owner: string): string => `github:installation:${owner.toLowerCase()}`,
	token: (installationId: number): string => `github:token:${installationId}`,
	installationRevision: (installationId: number): string =>
		`github:installation:revision:${installationId}`,
	timelineActivityIds: (subject: string): string => `github:timeline:activity-ids:${subject}`,
	timelineBackfillVersion: (target: string): string => `github:sync:version:${target}`,
	syncLock: (target: string): string => `github:sync:lock:${target}`,
	syncJobs: 'github:sync:jobs',
	// 백필은 소문자로 정규화된 owner/repo로, webhook은 GitHub 원래 대소문자로 같은 키를 쓴다.
	pullRequestFiles: (owner: string, repo: string, number: number): string =>
		`github:pr-files:${owner.toLowerCase()}/${repo.toLowerCase()}#${number}`,
	issueCreation: (command: string): string => `github:issue-create:${command}`,
	createCommentHistory: (operationId: string): string => `github:issue-write:create-comment:${operationId}`,
};
