import {
	Body as requestBody,
	Controller as controller,
	Headers as requestHeaders,
	HttpCode as httpCode,
	Inject as inject,
	Logger,
	Post as httpPost,
	UseGuards as useGuards,
} from '@nestjs/common';
import {
	ApiBody as apiBody,
	ApiHeader as apiHeader,
	ApiOkResponse as apiOkResponse,
	ApiOperation as apiOperation,
	ApiResponse as apiResponse,
	ApiTags as apiTags,
} from '@nestjs/swagger';
import type {Redis} from 'ioredis';
import {AppConfigService} from '../../../config/app-config.service.js';
import {gatewayApiErrorSchema} from '../../../config/swagger-schemas.js';
import {GithubAuthService} from '../../auth/github-auth.service.js';
import {
	readCommentAuthor,
} from '../../common/comment-author-marker.js';
import {REDIS_CLIENT} from '../../constants.js';
import {githubCacheKeys, PULL_REQUEST_FILES_TTL_SECONDS} from '../../github.cache.js';
import {githubField} from '../../github-field.js';
import {ProjectBoardWebhookHandler} from '../../project-board/project-board-webhook.handler.js';
import {PullRequestService} from '../../pull-request/pull-request.service.js';
import type {PullRequestFileState, PullRequestStateEvent} from '../kafka/event/pull-request-state.js';
import {toRepoIdentity} from '../kafka/event/repo-identity.js';
import {GithubReadModelEventProducers} from '../kafka/github-read-model-event-producers.js';
import {toPullRequestFileStates} from '../kafka/pull-request-file-state.mapper.js';
import {GithubBackfillService} from '../github-backfill.service.js';
import {RepoEventProducer} from '../kafka/repo-event.producer.js';
import {TeamGithubProducer} from '../kafka/team-github.producer.js';
import type {GithubWebhookPayload} from './github-webhook-payload.js';
import {GithubWebhookSignatureGuard} from './github-webhook-signature.guard.js';

const PR_FILE_REFRESH_ACTIONS = new Set(['opened', 'synchronize', 'reopened']);

@apiTags('webhook')
@controller('github/webhooks')
@useGuards(GithubWebhookSignatureGuard)
export class GithubWebhookController {
	private static readonly DISCONNECT_ACTIONS = new Set(['deleted']);

	private readonly logger = new Logger(GithubWebhookController.name);

	@inject(GithubBackfillService)
	private readonly backfillService!: GithubBackfillService;

	@inject(TeamGithubProducer)
	private readonly producer!: TeamGithubProducer;

	@inject(RepoEventProducer)
	private readonly repoEventProducer!: RepoEventProducer;

	@inject(GithubReadModelEventProducers)
	private readonly readModelProducers!: GithubReadModelEventProducers;

	@inject(PullRequestService)
	private readonly pullRequestService!: PullRequestService;

	@inject(ProjectBoardWebhookHandler)
	private readonly projectBoardWebhookHandler!: ProjectBoardWebhookHandler;

	@inject(GithubAuthService)
	private readonly authService!: GithubAuthService;

	@inject(REDIS_CLIENT)
	private readonly redis!: Redis;

	@inject(AppConfigService)
	private readonly config!: AppConfigService;

	// 알림(github.repo.event)은 사용자에게 보여주는 부가 정보라 실패해도 webhook 응답은 유지한다.
	// read-model state 발행은 반대로 실패 시 그대로 throw해 500을 반환한다 — GitHub가 전송 실패를
	// 재시도/재전송 대상으로 인지해야, 조용히 삼켜서 projection이 영구히 stale해지는 것을 막을 수 있다.
	// state를 먼저 실행하므로 state 실패로 인한 재시도가 이 알림을 중복 발행하지 않는다.
	private logNotificationFailure(eventName: string, error: unknown): void {
		this.logger.error(
			`Failed to publish GitHub notification [event=${eventName}]`,
			error instanceof Error ? error.stack : String(error),
		);
	}

	private async handleInstallation(
		payload: GithubWebhookPayload,
	): Promise<void> {
		// 'created'는 state가 없어 팀과 상관관계를 지을 수 없음 — 팀 연결은 setup 콜백에서만 처리하고 여기선 인증 캐시만 갱신
		// 'suspend'는 일시 중단일 뿐이라 연동을 끊지 않음 — 'unsuspend' 시 별도 이벤트 없이 API 호출이 다시 성공하며 자연히 복구됨
		const action = payload?.action;
		if (action === undefined || !payload.installation) {
			return;
		}

		const installationId = payload.installation.id;
		const owner = payload.installation.account?.login;
		if (action === 'created' && owner !== undefined) {
			await this.authService.cacheInstallation(owner, installationId);
			return;
		}

		if (!GithubWebhookController.DISCONNECT_ACTIONS.has(action)) {
			return;
		}

		if (owner !== undefined) {
			await this.authService.evictInstallation(owner, installationId);
		}

		const revision = await this.redis.incr(
			githubCacheKeys.installationRevision(installationId),
		);
		await this.producer.send('team.github.disconnected', {
			installationId,
			revision,
		});
	}

	// 조직 이름이 바뀌면 owner 이름으로 저장된 설치 캐시와 팀·프로젝트의 orgLogin이 모두 옛 이름으로 남는다.
	private async handleInstallationTarget(
		payload: GithubWebhookPayload,
	): Promise<void> {
		const orgLogin = payload.account?.login;
		if (orgLogin === undefined || payload.action !== 'renamed' || !payload.installation) {
			return;
		}

		const installationId = payload.installation.id;
		const previousLogin = payload.changes?.login?.from;
		if (previousLogin !== undefined) {
			await this.authService.evictInstallation(previousLogin, installationId);
		}

		await this.authService.cacheInstallation(orgLogin, installationId);

		const revision = await this.redis.incr(
			githubCacheKeys.installationRevision(installationId),
		);
		await this.producer.send('team.github.renamed', {
			installationId,
			orgLogin,
			revision,
		});
	}

	private async handleRepoEvent(
		eventName: string,
		payload: GithubWebhookPayload,
	): Promise<void> {
		const fullName = payload?.repository?.full_name;
		if (fullName === undefined || fullName === '') {
			return;
		}

		const [owner, repo] = fullName.split('/', 2);
		const action: string = payload.action ?? 'pushed';
		const summary = this.buildSummary(eventName, action, payload);

		await this.repoEventProducer.send({
			owner,
			repo,
			eventType: eventName,
			action,
			summary,
		});
	}

	private buildSummary(
		eventName: string,
		action: string,
		payload: GithubWebhookPayload,
	): string {
		if (eventName === 'push') {
			const commitCount = payload.commits?.length ?? 0;
			const ref = (payload.ref ?? '').replace(/^refs\/(?:heads|tags)\//v, '');
			const pusher = payload.pusher?.name ?? 'unknown';
			return `📦 ${pusher}님이 ${ref}에 커밋 ${commitCount}개를 푸시했습니다.`;
		}

		if (eventName === 'issues') {
			return `📝 이슈 #${payload.issue?.number} ${action}: ${payload.issue?.title} (${payload.issue?.html_url})`;
		}

		return eventName === 'pull_request' ? `🔀 PR #${payload.pull_request?.number} ${action}: ${payload.pull_request?.title} (${payload.pull_request?.html_url})` : `${eventName} 이벤트가 발생했습니다.`;
	}

	private async handleInstallationRepositoriesState(payload: GithubWebhookPayload): Promise<void> {
		const installationId = payload.installation?.id;
		if (installationId === undefined) {
			return;
		}

		const sourceOccurredAt = new Date().toISOString();
		const changes = [
			...(payload.repositories_added ?? []).map(repository => ({repository, deleted: false})),
			...(payload.repositories_removed ?? []).map(repository => ({repository, deleted: true})),
		];
		await Promise.all(changes.map(async ({repository, deleted}) => this.sendRepoState({
			installationId,
			fullName: repository.full_name,
			isPrivate: repository.private ?? false,
			deleted,
			sourceOccurredAt,
		})));
	}

	private async handleRepositoryState(payload: GithubWebhookPayload): Promise<void> {
		const installationId = payload.installation?.id;
		const fullName = payload.repository?.full_name;
		if (installationId === undefined || fullName === undefined || fullName === '') {
			return;
		}

		const [owner, repo] = fullName.split('/', 2);
		const isPrivate = payload.repository?.private ?? false;
		// 백필과 같은 기준(수신 시각)을 버전으로 쓴다 — repository.updated_at은 삭제 시 갱신되지 않아
		// 백필 시각보다 오래된 이벤트로 버려질 수 있다.
		const sourceOccurredAt = new Date().toISOString();
		// 이름 변경(renamed)/이전(transferred)은 projection 키(owner/repo)가 바뀌므로 이전 키를 삭제 처리한다.
		const previousFullName = this.previousRepoFullName(payload.changes, owner, repo);
		// 대소문자만 바뀐 경우는 projection 키가 같으므로 이전 키를 삭제하지 않는다.
		if (toRepoIdentity(previousFullName) !== toRepoIdentity(fullName)) {
			await this.sendRepoState({
				installationId, fullName: previousFullName, isPrivate, deleted: true, sourceOccurredAt,
			});
		}

		await this.sendRepoState({
			installationId, fullName, isPrivate, deleted: payload.action === 'deleted', sourceOccurredAt,
		});
	}

	private previousRepoFullName(
		changes: GithubWebhookPayload['changes'],
		owner: string,
		repo: string,
	): string {
		const previousOwner = changes?.owner?.from?.organization?.login ?? changes?.owner?.from?.user?.login ?? owner;
		return `${previousOwner}/${changes?.repository?.name?.from ?? repo}`;
	}

	private async sendRepoState(parameters: {
		installationId: number;
		fullName: string;
		isPrivate: boolean;
		deleted: boolean;
		sourceOccurredAt: string;
	}): Promise<void> {
		const {installationId, fullName, isPrivate, deleted, sourceOccurredAt} = parameters;
		const [owner, repo] = fullName.split('/', 2);
		await this.readModelProducers.repo.send({
			installationId,
			owner,
			repo,
			fullName,
			private: isPrivate,
			htmlUrl: `https://github.com/${fullName}`,
			deleted,
			sourceOccurredAt,
		});
	}

	private async handleIssueState(payload: GithubWebhookPayload): Promise<void> {
		const fullName = payload.repository?.full_name;
		const {issue} = payload;
		if (
			fullName === undefined || fullName === '' || issue?.number === undefined
			// GitHub의 issues 이벤트는 PR에 대해서도 발생하지 않지만, 방어적으로 pull_request
			// 필드가 있으면 건너뛴다(이 경우는 'pull_request' 이벤트가 담당한다).
			|| issue.pull_request !== undefined
		) {
			return;
		}

		const [owner, repo] = fullName.split('/', 2);
		await this.readModelProducers.issue.send({
			owner,
			repo,
			number: issue.number,
			title: issue.title ?? '',
			author: issue.user?.login ?? 'ghost',
			state: issue.state ?? 'open',
			htmlUrl: issue.html_url ?? '',
			labels: issue.labels?.map(label => label.name) ?? [],
			createdAt: issue.created_at ?? new Date().toISOString(),
			updatedAt: issue.updated_at ?? new Date().toISOString(),
			// 다른 repo로 옮겨진 이슈는 원래 repo 기준으로 삭제 처리한다.
			deleted: payload.action === 'deleted' || payload.action === 'transferred',
			sourceOccurredAt: issue.updated_at ?? new Date().toISOString(),
		});
	}

	private async handlePullRequestState(payload: GithubWebhookPayload): Promise<void> {
		const fullName = payload.repository?.full_name;
		const pr = payload.pull_request;
		if (fullName === undefined || fullName === '' || pr?.number === undefined) {
			return;
		}

		const [owner, repo] = fullName.split('/', 2);
		const action = payload.action ?? '';
		const isBaseChanged = action === 'edited' && payload.changes?.base !== undefined;
		const files = await this.resolvePullRequestFiles({
			owner, repo, number: pr.number, action, isBaseChanged,
		});

		await this.readModelProducers.pullRequest.send(
			this.buildPullRequestStateEvent({owner, repo, number: pr.number}, pr, files),
		);
	}

	/**
     파일 목록은 webhook payload에 없어 직접 조회해야 한다. 매번 조회하면 rate limit을 낭비하니
     opened/synchronize/reopened나 base 브랜치 변경, 캐시가 없을 때만 다시 조회하고, 그 결과를 Redis에
     캐시해 다른 액션에서도 함께 실어 보낸다 — 이 토픽은 key로 compaction되므로, 파일 없는 이벤트만 남으면
     과거에 조회한 파일 목록이 영구히 사라질 수 있기 때문이다.
     조회가 실패하면 어느 경로든 files 없이 보낸다. GitHub는 실패한 webhook을 자동으로 다시 보내지 않으므로,
     파일 목록 때문에 opened나 closed 같은 상태 변화까지 잃지 않게 한다(consumer는 기존 파일 목록을 유지한다).
     */
	private async resolvePullRequestFiles(parameters: {
		owner: string;
		repo: string;
		number: number;
		action: string;
		isBaseChanged: boolean;
	}): Promise<PullRequestFileState[] | undefined> {
		const {owner, repo, number, action, isBaseChanged} = parameters;
		if (!isBaseChanged && !PR_FILE_REFRESH_ACTIONS.has(action)) {
			let cached: string | undefined;
			try {
				cached = await this.redis.get(githubCacheKeys.pullRequestFiles(owner, repo, number)) ?? undefined;
				if (cached !== undefined) {
					return JSON.parse(cached) as PullRequestFileState[];
				}
			} catch (error) {
				this.logger.warn(
					`Failed to read cached pull request files, sending state without files [pr=${owner}/${repo}#${number}]`,
					error instanceof Error ? error.stack : String(error),
				);
				if (cached !== undefined) {
					await this.evictPullRequestFiles(owner, repo, number, cached);
				}

				return undefined;
			}
		}

		try {
			return await this.fetchPullRequestFiles(owner, repo, number);
		} catch (error) {
			this.logger.warn(
				`Failed to fetch pull request files, sending state without files [pr=${owner}/${repo}#${number}]`,
				error instanceof Error ? error.stack : String(error),
			);
			await this.evictPullRequestFiles(owner, repo, number);
			return undefined;
		}
	}

	/**
     조회에 실패하면 이전 push의 파일 목록 캐시를 지운다. 남겨 두면 다음 push 전까지 labeled나 edited 같은
     이벤트가 오래된 목록을 다시 싣는다. 지우면 다음 이벤트가 파일 목록을 다시 조회한다.
     캐시 삭제가 실패해도 PR 상태는 보내야 하므로 경고만 남긴다.
     */
	private async evictPullRequestFiles(owner: string, repo: string, number: number, expectedValue?: string): Promise<void> {
		const key = githubCacheKeys.pullRequestFiles(owner, repo, number);
		try {
			if (expectedValue === undefined) {
				await this.redis.del(key);
			} else {
				await this.redis.call('DELEX', key, 'IFEQ', expectedValue);
			}
		} catch (error) {
			this.logger.warn(
				`Failed to evict pull request files cache [pr=${owner}/${repo}#${number}]`,
				error instanceof Error ? error.stack : String(error),
			);
		}
	}

	private async fetchPullRequestFiles(owner: string, repo: string, number: number): Promise<PullRequestFileState[]> {
		const fileStates = toPullRequestFileStates(await this.pullRequestService.listPullRequestFiles(owner, repo, number));
		await this.redis.set(
			githubCacheKeys.pullRequestFiles(owner, repo, number),
			JSON.stringify(fileStates),
			'EX',
			PULL_REQUEST_FILES_TTL_SECONDS,
		);
		return fileStates;
	}

	private buildPullRequestStateEvent(
		{owner, repo, number}: {owner: string; repo: string; number: number},
		pr: NonNullable<GithubWebhookPayload['pull_request']>,
		files: PullRequestFileState[] | undefined,
	): PullRequestStateEvent {
		const now = new Date().toISOString();
		return {
			owner,
			repo,
			number,
			title: pr.title ?? '',
			body: pr.body ?? null,
			author: pr.user?.login ?? 'ghost',
			state: pr.state ?? 'open',
			draft: pr.draft ?? false,
			merged: pr.merged ?? false,
			htmlUrl: pr.html_url ?? '',
			labels: pr.labels?.map(label => label.name) ?? [],
			headRef: pr.head?.ref ?? '',
			baseRef: pr.base?.ref ?? '',
			createdAt: pr.created_at ?? now,
			updatedAt: pr.updated_at ?? now,
			sourceOccurredAt: pr.updated_at ?? now,
			...(files !== undefined && {files}),
		};
	}

	private async handleLabelState(payload: GithubWebhookPayload): Promise<void> {
		const fullName = payload.repository?.full_name;
		const {label} = payload;
		if (fullName === undefined || fullName === '' || label?.name === undefined) {
			return;
		}

		const [owner, repo] = fullName.split('/', 2);
		const sourceOccurredAt = new Date().toISOString();
		// 라벨 projection은 이름이 키라, 이름이 바뀌면 이전 이름 행을 삭제 처리한다.
		const previousName = payload.action === 'edited' ? payload.changes?.name?.from : undefined;
		// GitHub 라벨 이름도 대소문자를 구분하지 않아, 대소문자만 바뀐 경우는 같은 projection 행이다.
		if (previousName !== undefined && previousName.toLowerCase() !== label.name.toLowerCase()) {
			await this.readModelProducers.label.send({
				owner,
				repo,
				name: previousName,
				color: label.color ?? '',
				deleted: true,
				sourceOccurredAt,
			});
		}

		await this.readModelProducers.label.send({
			owner,
			repo,
			name: label.name,
			color: label.color ?? '',
			deleted: payload.action === 'deleted',
			sourceOccurredAt,
		});
	}

	private async handleIssueCommentState(payload: GithubWebhookPayload): Promise<void> {
		const fullName = payload.repository?.full_name;
		const {comment} = payload;
		const parentNumber = payload.issue?.number;
		if (parentNumber === undefined || fullName === undefined || fullName === '' || comment?.id === undefined) {
			return;
		}

		const [owner, repo] = fullName.split('/', 2);
		const {author, body} = readCommentAuthor(comment, this.config.githubAppId);
		await this.readModelProducers.issueComment.send({
			owner,
			repo,
			commentId: comment.id,
			parentType: payload.issue?.pull_request === undefined ? 'ISSUE' : 'PULL_REQUEST',
			parentNumber,
			author,
			body,
			htmlUrl: comment.html_url ?? '',
			createdAt: comment.created_at ?? new Date().toISOString(),
			updatedAt: comment.updated_at ?? new Date().toISOString(),
			deleted: payload.action === 'deleted',
			sourceOccurredAt: comment.updated_at ?? new Date().toISOString(),
		});
	}

	private async handleProjectContent(payload: GithubWebhookPayload, contentNodeId: string | undefined): Promise<void> {
		const owner = payload.repository?.full_name?.split('/', 1)[0];
		if (owner !== undefined && owner !== '') {
			await this.projectBoardWebhookHandler.handleContentChanged(owner, contentNodeId);
		}
	}

	private enqueueTimeline(payload: GithubWebhookPayload): void {
		const number = payload.issue?.number ?? payload.pull_request?.number;
		const fullName = payload.repository?.full_name;
		if (number === undefined || fullName === undefined || fullName === '') {
			return;
		}

		const [owner, repo] = fullName.split('/', 2);
		void this.backfillService.enqueue({
			type: 'TIMELINE', owner, repo, number,
		});
	}

	@httpPost()
	@httpCode(200)
	@apiOperation({
		summary: 'GitHub 웹훅 수신',
		description: 'GitHub 앱 설치, 저장소, 푸시, 이슈, PR, 라벨, 댓글, 리뷰, 프로젝트 이벤트를 처리합니다. 그 외 이벤트는 무시하고 HTTP 200을 반환합니다.',
	})
	@apiHeader({
		name: 'X-GitHub-Event', description: 'GitHub 이벤트 이름', required: true, schema: {type: 'string', example: 'issues'},
	})
	@apiHeader({
		name: 'X-Hub-Signature-256', description: '웹훅 비밀 키와 원본 본문으로 계산한 HMAC-SHA256 (sha256= 접두사 포함)', required: true, schema: {type: 'string'},
	})
	@apiBody({
		description: 'X-GitHub-Event에 해당하는 JSON 본문 (이벤트별 필드 상이)',
		schema: {
			type: 'object',
			additionalProperties: true,
			example: {
				action: 'opened', installation: {id: 12_345}, repository: {[githubField.fullName]: 'octo-org/example'}, issue: {number: 1, title: '새 이슈', state: 'open'},
			},
		},
	})
	@apiOkResponse({
		description: '이벤트 처리/미지원 이벤트 무시 완료',
		schema: {
			type: 'object',
			required: ['status', 'code', 'message', 'data'],
			properties: {
				status: {type: 'string', example: '200 OK'},
				code: {type: 'integer', enum: [200]},
				message: {type: 'string', example: 'OK'},
				data: {type: 'object', required: ['ok'], properties: {ok: {type: 'boolean', enum: [true]}}},
			},
		},
	})
	@apiResponse({status: 400, description: 'JSON 본문 형식 오류', schema: gatewayApiErrorSchema})
	@apiResponse({status: 401, description: '웹훅 서명 누락/불일치', schema: gatewayApiErrorSchema})
	@apiResponse({status: 413, description: '요청 본문 크기 제한 초과', schema: gatewayApiErrorSchema})
	@apiResponse({status: 500, description: '이벤트 반영 실패', schema: gatewayApiErrorSchema})
	@apiResponse({status: 'default', description: '기타 요청/서버 오류', schema: gatewayApiErrorSchema})
	async handle(
		@requestHeaders('x-github-event') eventName: string,
		@requestBody() payload: GithubWebhookPayload,
	): Promise<{ok: true}> {
		switch (eventName) {
			case 'installation': {
				await this.handleInstallation(payload);
				break;
			}

			case 'installation_target': {
				await this.handleInstallationTarget(payload);
				break;
			}

			case 'push': {
				await this.handleRepoEvent(eventName, payload);
				break;
			}

			case 'issues': {
				await Promise.all([
					this.handleIssueState(payload),
					this.handleProjectContent(payload, payload.issue?.node_id),
				]);
				await this.handleRepoEvent(eventName, payload).catch((error: unknown) => {
					this.logNotificationFailure(eventName, error);
				});
				this.enqueueTimeline(payload);
				break;
			}

			case 'pull_request': {
				await Promise.all([
					this.handlePullRequestState(payload),
					this.handleProjectContent(payload, payload.pull_request?.node_id),
				]);
				await this.handleRepoEvent(eventName, payload).catch((error: unknown) => {
					this.logNotificationFailure(eventName, error);
				});
				this.enqueueTimeline(payload);
				break;
			}

			case 'projects_v2_item': {
				await this.projectBoardWebhookHandler.handleProjectItem(payload);
				break;
			}

			case 'projects_v2': {
				await this.projectBoardWebhookHandler.handleProject(payload);
				break;
			}

			case 'installation_repositories': {
				await this.handleInstallationRepositoriesState(payload);
				break;
			}

			case 'repository': {
				await this.handleRepositoryState(payload);
				break;
			}

			case 'label': {
				await this.handleLabelState(payload);
				break;
			}

			case 'pull_request_review_comment':
			case 'pull_request_review': {
				this.enqueueTimeline(payload);
				break;
			}

			case 'issue_comment': {
				await this.handleIssueCommentState(payload);
				this.enqueueTimeline(payload);
				break;
			}

			default: {
				this.logger.log(`Ignoring unhandled GitHub event: ${eventName}`);
			}
		}

		return {ok: true};
	}
}
