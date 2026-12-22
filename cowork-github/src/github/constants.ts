import {githubField} from './github-field.js';

export const REDIS_CLIENT = 'REDIS_CLIENT';

export const GITHUB_API = 'https://api.github.com';
export const GITHUB_OAUTH_ACCESS_TOKEN_URL = 'https://github.com/login/oauth/access_token';
export const GITHUB_HEADERS = {
	[githubField.accept]: 'application/vnd.github+json',
	'X-GitHub-Api-Version': '2022-11-28',
} as const;

// Axios waits without limit by default. A Kafka command handler calls GitHub several times, so a stalled
// call must fail well inside the kafkajs 30-second session timeout. (d1ng1724, 2026-12-17T08:27:10Z)
export const GITHUB_HTTP_TIMEOUT_MS = 10_000;

export const githubAuthHeaders = (token: string) => ({...GITHUB_HEADERS, [githubField.authorization]: `Bearer ${token}`});

// Installation access tokens expire after one hour; refresh them five minutes early.
export const DEFAULT_GITHUB_TOKEN_CACHE_TTL_SECONDS = 3300;
export const DEFAULT_GITHUB_INSTALLATION_CACHE_TTL_SECONDS = 86_400;
export const DEFAULT_GITHUB_ISSUE_MAX_RETRIES = 3;
export const GITHUB_USER_INSTALLATIONS_PAGE_SIZE = 100;
// 잘못된 페이지 응답이 무한 반복을 만들지 않도록 조회 페이지 수를 제한한다.
export const GITHUB_USER_INSTALLATIONS_MAX_PAGES = 100;

export const GITHUB_PR_MERGE_METHOD = 'squash' as const;
export const GITHUB_PR_WRITE_PERMISSIONS = [
	'write',
	'maintain',
	'admin',
] as const;
