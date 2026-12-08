import {Buffer} from 'node:buffer';
import {createHash, randomUUID} from 'node:crypto';
import {
	BadRequestException,
	ConflictException,
	ForbiddenException,
	forwardRef,
	Inject as inject,
	Injectable as injectable,
	Logger,
	NotFoundException,
	ServiceUnavailableException,
} from '@nestjs/common';
import {Types} from 'mongoose';
import {ConfirmedAttachment} from '../storage/attachment-upload.schema.js';
import {ElasticsearchService, type SearchHit} from '../search/elasticsearch.service.js';
import {ObjectStorageService} from '../storage/object-storage.service.js';
import {BlockService} from '../block/block.service.js';
import {type Nullable} from '../common/type/nullable.js';
import {ProjectionReadinessService} from '../common/kafka/projection-readiness.service.js';
import {MessageEmbedService} from './embeds/message-embed.service.js';
import {publicAttachments, toMessageBroadcastPayload} from './repository/message.repository.js';
import {MessageDocument} from './schema/index.js';
import {
	EditMessageDto,
	SendMessageDto,
	ConfirmFileUploadRequestDto,
	CreateFileUploadUrlRequestDto,
	CreateFileUploadUrlResponseDto,
	CreateGithubIssueDto,
	SlashCommand,
	SlashCommandDto,
	SearchMessagesDto,
	SearchTeamMessagesDto,
	SearchMessagesResponseDto,
	FileListQueryDto,
	FileListResponseDto,
	GetMessagesDto,
	ChannelUserContext,
	MessageUserContext,
	UserContext,
} from './dto/index.js';
import {ChatMessageProducer} from './kafka/chat-message.producer.js';
import {TeamAgentPolicyService} from './service/team-agent-policy.service.js';
import {ChatGithubIssueCommandProducer} from './kafka/chat-github-issue.producer.js';
import {
	ProjectClient,
	ChannelClient,
	UserClient,
	UnreadCounterService,
	type ChannelActionPermission,
	type MessageScope,
	ChannelMessageReadAccessService,
	ChannelReadService,
	SlowmodeService,
	TagSpamService,
	type TagSpamReservation,
	RoomSocket,
	resolveMessageScope,
	checkThreadTarget,
	sendPermission,
	type ThreadTargetError,
} from './service/index.js';
import {CHAT_SOCKET_SERVER, type ChatSocketServerProvider} from './chat-socket-server.token.js';
import {
	MessageRepository,
	MessageRow,
	DmParticipantRepository,
	ChannelReadStateRepository,
	TeamMemberProjectionRepository,
	ChannelProjectionRepository,
	AttachmentDeletionRepository,
	ThreadProjectionRepository,
} from './repository/index.js';
import {
	MessageSearchDeletionService,
	attachSearchHitAttachments,
	isSearchIndexed,
	type SearchHitWithAttachments,
} from './search/index.js';

const SYSTEM_AUTHOR_ID = 0;
const SYSTEM_AUTHOR_NAME = 'System';
const FILE_SHARE_VIEW_TYPE = 'FILE_SHARE';
const DM_CHANNEL_TYPE = 'DM';

/**
 시스템 메시지를 저장했지만 실시간으로 보내지 못했다. Kafka 재전달로 다시 보내도록 던진다.
 */
export class SystemMessageBroadcastSkippedError extends Error {
	constructor(channelId: number, messageId: string) {
		super(`system message broadcast skipped channelId=${channelId} messageId=${messageId}`);
		this.name = 'SystemMessageBroadcastSkippedError';
	}
}

function threadTargetException(error: ThreadTargetError): Error {
	switch (error) {
		case 'THREAD_NOT_FOUND': {
			return new NotFoundException('스레드를 찾을 수 없습니다');
		}

		case 'THREAD_ARCHIVED': {
			return new ConflictException('보관된 스레드에는 메시지를 보낼 수 없습니다');
		}

		case 'PARENT_THREAD_MISMATCH': {
			return new BadRequestException('답장 대상은 보내는 메시지와 같은 스레드의 메시지여야 합니다');
		}
	}
}

function presentString(value: Nullable<string> | undefined): string | undefined {
	return typeof value === 'string' && value !== '' ? value : undefined;
}

function deriveGithubIssueCommandId(ctx: ChannelUserContext, dto: CreateGithubIssueDto, idempotencyKey: string): string {
	if (idempotencyKey.length === 0 || idempotencyKey.length > 200) {
		throw new BadRequestException('Idempotency-Key가 올바르지 않습니다');
	}

	// 요청 내용까지 섞어, 같은 키를 다른 채널·내용에 다시 쓴 요청이 결과 없이 중복으로 버려지지 않게 한다.
	const input = JSON.stringify([ctx.userId, ctx.channelId, dto.projectId, dto.title, dto.body ?? null, idempotencyKey]);
	const hex = createHash('sha256').update(input).digest('hex').slice(0, 32);
	return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/**
 채팅 서비스의 핵심 비즈니스 로직 클래스.

 채널 멤버십 검증, 메시지 CRUD, 파일 업로드/삭제, 이모지 반응,
 메시지 고정, Elasticsearch 검색, GitHub 이슈 발행을 담당한다.
 Socket.IO 브로드캐스트는 `ChatGateway.server`를 통해 수행하며, `chat.gateway.ts`를 import하면
 순환 참조가 생기므로 `CHAT_SOCKET_SERVER` 토큰으로 주입한다.
 */
@injectable()
export class ChatService {
	private readonly logger = new Logger(ChatService.name);

	@inject()
	private readonly messageRepository!: MessageRepository;

	@inject()
	private readonly messageEmbeds!: MessageEmbedService;

	@inject()
	private readonly threadProjectionRepository!: ThreadProjectionRepository;

	@inject()
	private readonly projectionReadiness!: ProjectionReadinessService;

	@inject()
	private readonly dmParticipantRepository!: DmParticipantRepository;

	@inject()
	private readonly readStateRepository!: ChannelReadStateRepository;

	@inject()
	private readonly teamMemberRepository!: TeamMemberProjectionRepository;

	@inject()
	private readonly channelMessageReadAccess!: ChannelMessageReadAccessService;

	@inject()
	private readonly elasticsearchService!: ElasticsearchService;

	@inject()
	private readonly objectStorageService!: ObjectStorageService;

	@inject()
	private readonly chatMessageProducer!: ChatMessageProducer;

	@inject()
	private readonly chatGithubIssueCommandProducer!: ChatGithubIssueCommandProducer;

	@inject()
	private readonly projectClient!: ProjectClient;

	@inject()
	private readonly channelClient!: ChannelClient;

	@inject()
	private readonly userClient!: UserClient;

	@inject()
	private readonly blockService!: BlockService;

	@inject(forwardRef(() => CHAT_SOCKET_SERVER))
	private readonly chatGateway!: ChatSocketServerProvider;

	@inject()
	private readonly unreadCounterService!: UnreadCounterService;

	@inject()
	private readonly messageSearchDeletion!: MessageSearchDeletionService;

	@inject()
	private readonly attachmentDeletions!: AttachmentDeletionRepository;

	@inject()
	private readonly channelProjectionRepository!: ChannelProjectionRepository;

	@inject()
	private readonly slowmodeService!: SlowmodeService;

	@inject()
	private readonly tagSpamService!: TagSpamService;

	@inject()
	private readonly teamAgentPolicyService!: TeamAgentPolicyService;

	@inject()
	private readonly channelReadService!: ChannelReadService;

	/**
     DM 메시지 전송 가능 여부를 검사한다.
     수신자가 발신자를 차단했으면 `ForbiddenException`을 던지고,
     전송 가능하고 `shouldReveal`이 참이면 양쪽 멤버의 숨김(isHidden) 상태를 해제해 대화 목록에 다시 노출시킨다.
     */
	private async verifyDmSendable(channelId: number, senderId: number, shouldReveal: boolean): Promise<void> {
		const members = await this.dmParticipantRepository.findByChannelId(channelId);
		const receiver = members.find(member => member.userId !== senderId);
		if (!receiver) {
			return;
		}

		if (await this.blockService.isBlocked(receiver.userId, senderId)) {
			throw new ForbiddenException('상대방이 회원님을 차단하여 메시지를 보낼 수 없습니다');
		}

		if (!shouldReveal) {
			return;
		}

		await Promise.all([
			this.dmParticipantRepository.setHidden(channelId, senderId, false),
			this.dmParticipantRepository.setHidden(channelId, receiver.userId, false),
		]);
	}

	/**
     여러 채널의 안읽음 수를 조회한다. Redis 캐시(`UnreadCounterService`)를 우선 조회하고,
     캐시 미스가 발생한 채널만 MongoDB 집계(`countUnreadForChannels`)로 재계산해 캐시를 채운다.
     Redis 오류 시에는 전체를 MongoDB로 폴백하므로 캐시 유무와 무관하게 항상 정확한 값을 반환한다.

     `channelIds`는 읽기 권한이 있는 채널 ID 목록이며, 팀 unread와 DM 목록이 함께 쓴다.
     `hiddenSystemChannelIds`는 음성 채널 로그를 볼 수 없어 SYSTEM 메시지를 세지 않을 채널이다.

     @returns channelId → 안읽음 수 매핑
     */
	private async getUnreadCounts(
		userId: number,
		channelIds: number[],
		hiddenSystemChannelIds = new Set<number>(),
		joinedAt?: Date,
	): Promise<Map<number, number>> {
		if (channelIds.length === 0) {
			return new Map();
		}

		const cached = await this.unreadCounterService.getMany(userId, channelIds, joinedAt);
		const missedIds = cached ? cached.misses : channelIds;
		if (missedIds.length === 0) {
			return cached!.hits;
		}

		const readStates = await this.readStateRepository.findForChannels(missedIds, userId);
		const recomputed = await this.messageRepository.countUnreadForChannels(readStates.map(state => ({
			...state, joinedAt, shouldExcludeSystem: hiddenSystemChannelIds.has(state.channelId),
		})));
		// 집계 중 읽음 처리가 끝났다면 이 값은 오래된 위치 기준이므로, 기준 위치를 함께 넘겨 최신 값을 덮지 않게 한다.
		const filled = new Map(readStates.map(({channelId, lastReadMessageId}) => [channelId, {
			count: recomputed.get(channelId) ?? 0,
			joinedAt,
			readCursor: lastReadMessageId?.toHexString() ?? null,
		}]));
		void this.unreadCounterService.setMany(userId, filled);

		const result = new Map(cached?.hits);
		for (const [channelId, {count}] of filled) {
			result.set(channelId, count);
		}

		return result;
	}

	/**
     `MessageRow`를 응답 DTO 형태로 변환한다.
     `reactions`의 `myReaction` 필드는 요청자가 해당 이모지로 반응했는지 여부다.
     */
	private toMessageResponse(row: MessageRow, userId: number) {
		return {
			...row,
			attachments: publicAttachments(row.attachments),
			reactions: (row.reactions ?? []).map(r => ({
				emoji: r.emoji,
				count: r.userIds.length,
				myReaction: r.userIds.includes(userId),
			})),
		};
	}

	/**
     Base64 인코딩된 fileId에서 messageId를 추출한다.
     fileId는 `{ messageId: string }` 형태의 JSON을 base64로 인코딩한 값이다.

     @throws BadRequestException fileId 형식이 유효하지 않은 경우
     */
	private decodeFileId(fileId: string): string {
		try {
			const parsed = JSON.parse(Buffer.from(fileId, 'base64url').toString('utf8')) as {
				messageId?: unknown;
			};
			if (typeof parsed.messageId !== 'string' || !Types.ObjectId.isValid(parsed.messageId)) {
				throw new BadRequestException('유효하지 않은 fileId입니다');
			}

			return parsed.messageId;
		} catch {
			throw new BadRequestException('유효하지 않은 fileId입니다');
		}
	}

	/**
     채널 접근, 메시지 소속과 작업별 소유권·역할 권한을 검증한다.

     @throws ForbiddenException 멤버가 아니거나, 다른 채널의 메시지이거나, 소유권 없는 경우
     @throws NotFoundException 메시지가 존재하지 않는 경우
     */
	private async findAndVerifyMessage(
		ctx: MessageUserContext,
		action: 'edit' | 'delete' | 'pin',
	): Promise<MessageDocument> {
		await this.requireChannelRead(ctx.channelId, ctx.userId);
		const message = await this.messageRepository.findById(ctx.messageId);
		if (!message) {
			throw new NotFoundException('메시지를 찾을 수 없습니다');
		}

		if (message.channelId !== ctx.channelId) {
			throw new ForbiddenException('해당 채널의 메시지가 아닙니다');
		}

		await this.requireVisibleMessage(ctx.channelId, ctx.userId, message);
		if (action === 'pin') {
			await this.channelMessageReadAccess.requirePermission(ctx.channelId, ctx.userId, 'message_pin');
		} else if (message.authorId !== ctx.userId) {
			if (action === 'edit') {
				throw new ForbiddenException('본인 메시지만 수정할 수 있습니다');
			}

			await this.channelMessageReadAccess.requirePermission(ctx.channelId, ctx.userId, 'message_manage');
		}

		await this.requireWritableChannel(ctx.channelId);
		return message;
	}

	/**
     사용자가 이 채널의 음성 채널 로그(SYSTEM 메시지)를 볼 수 없는지 확인한다. 음성 채널이 아니면 false다.
     */
	private async isVoiceLogHidden(channelId: number, userId: number): Promise<boolean> {
		const hidden = await this.channelMessageReadAccess.requireVoiceLogHiddenChannelIds(userId, [channelId]);
		return hidden.has(channelId);
	}

	/**
     음성 채널 로그(SYSTEM 메시지)를 볼 수 없는 사용자에게는 그 메시지가 없는 것처럼 다룬다.

     `message`는 채널 소속을 확인한 메시지다. 주지 않으면 `channelId`에서 `messageId`를 찾는다.

     @throws NotFoundException 사용자가 볼 수 없는 음성 채널 로그인 경우
     */
	private async requireVisibleMessage(
		channelId: number,
		userId: number,
		message: Nullable<Pick<MessageDocument, 'type'>> | string,
	): Promise<void> {
		if (!(await this.isVoiceLogHidden(channelId, userId))) {
			return;
		}

		const target = typeof message === 'string'
			? await this.messageRepository.findByIdAndChannelId(message, channelId)
			: message;
		if (target?.type === 'SYSTEM') {
			throw new NotFoundException('메시지를 찾을 수 없습니다');
		}
	}

	/**
     첨부 삭제 의도를 먼저 기록한 뒤 메시지를 삭제한다.
     의도 기록이 실패하면 메시지는 그대로 남으므로, 메시지가 사라졌다면 지울 객체 키가 항상 남아 있다.
     객체는 메시지가 사라진 것을 확인한 워커가 지운다. 색인 대상 메시지는 삭제 tombstone을 먼저 기록한 뒤 삭제하므로
     검색 색인에서도 반드시 제거된다. 이 요청이 삭제를 완결했을 때만 `message:deleted` 이벤트를 emit한다.
     */
	private async deleteMessageAndAttachments(
		message: Pick<MessageDocument, 'authorId' | 'attachments'>, messageId: string, channelId: number,
	): Promise<void> {
		const objectKeys = message.attachments.flatMap(attachment => {
			try {
				const objectKey = attachment.objectKey ?? this.objectStorageService.extractObjectKey(attachment.url ?? '');
				if (objectKey.startsWith(`chat-files/${channelId}/${message.authorId}/`)) {
					return [objectKey];
				}

				this.logger.warn(`Skipping deletion of out-of-scope objectKey [key=${objectKey}]`);
			} catch (error) {
				this.logger.warn('Skipping deletion of attachment without a valid object key', error);
			}

			return [];
		});
		if (objectKeys.length > 0) {
			await this.attachmentDeletions.record({messageId, channelId, objectKeys});
			// 같은 clientMessageId 재전송이 지워질 객체를 다시 연결하지 못하게 업로드 기록을 먼저 지운다.
			await this.objectStorageService.releaseUploads(objectKeys);
		}

		const result = await this.messageSearchDeletion.deleteMessage(messageId);
		if (result === 'DELETED') {
			await this.channelMessageReadAccess.emitToReadableChannelUsers(this.chatGateway.server, channelId, {event: 'message:deleted', payload: {messageId}});
		}
	}

	/**
     업로더 ID 목록에 대한 표시 이름을 로컬 사용자 프로필과 팀 멤버 projection에서 조회한다.
     `SYSTEM_AUTHOR_ID(0)` 이하이면 projection 조회 없이 'System'으로 처리한다.

     `teamId`의 팀 닉네임을 적용한다. 팀에 속하지 않은 채널이면 `teamId`는 null이다.

     @returns uploaderId → 표시 이름 매핑
     */
	private async loadUploaderNames(
		items: Array<{uploaderId: number}>,
		teamId: Nullable<number>,
	): Promise<Map<number, string>> {
		const uniqueUploaderIds = [...new Set(items.map(item => item.uploaderId))];
		const systemIds = uniqueUploaderIds.filter(id => id <= SYSTEM_AUTHOR_ID);
		const realIds = uniqueUploaderIds.filter(id => id > SYSTEM_AUTHOR_ID);

		const names = await this.userClient.getDisplayNames(realIds, teamId);
		for (const systemId of systemIds) {
			names.set(systemId, SYSTEM_AUTHOR_NAME);
		}

		return names;
	}

	/**
     보관된 채널은 읽기 전용이다. 쓰기 요청은 권한 검사를 통과한 뒤 이 검사로 거부한다.

     @throws ConflictException 보관된 채널인 경우
     */
	private async requireWritableChannel(channelId: number): Promise<void> {
		const channel = await this.channelProjectionRepository.findById(channelId);
		if (channel?.archived === true) {
			throw new ConflictException('보관된 채널은 변경할 수 없습니다');
		}
	}

	private async withoutArchivedChannels(channelIds: number[]): Promise<number[]> {
		if (channelIds.length === 0) {
			return channelIds;
		}

		const channels = await this.channelProjectionRepository.findByIds(channelIds);
		const archived = new Set(channels.filter(channel => channel.archived === true).map(channel => channel.channelId));
		return channelIds.filter(channelId => !archived.has(channelId));
	}

	/**
     검색 색인에는 첨부가 없으므로 원본 메시지의 첨부를 한 번에 조회해 검색 결과에 붙인다.
     */
	private async withSearchHitAttachments(hits: SearchHit[]): Promise<SearchHitWithAttachments[]> {
		if (hits.length === 0) {
			return [];
		}

		const rows = await this.messageRepository.findAttachmentsByIds(hits.map(hit => hit.messageId));
		return attachSearchHitAttachments(hits, rows);
	}

	/**
     답장 원본과 스레드가 메시지를 보낼 곳과 맞는지 확인한다.

     @throws NotFoundException 답장 원본이나 스레드가 없는 경우
     @throws ConflictException 스레드가 보관된 경우
     @throws BadRequestException 답장 원본이 다른 스레드(또는 채널)의 메시지인 경우
     @throws ServiceUnavailableException 스레드 projection이 준비되지 않은 경우
     */
	private async requireSendTarget(
		ctx: ChannelUserContext, parentMessageId: string | undefined, threadId: number | undefined,
	): Promise<void> {
		const {channelId} = ctx;
		let parent: Nullable<MessageDocument> | undefined;
		if (parentMessageId !== undefined && parentMessageId !== '') {
			parent = await this.messageRepository.findByIdAndChannelId(parentMessageId, channelId);
			if (!parent || (parent.type === 'SYSTEM' && await this.isVoiceLogHidden(channelId, ctx.userId))) {
				throw new NotFoundException('답장 대상 메시지를 찾을 수 없습니다');
			}
		}

		let thread;
		if (threadId !== undefined) {
			if (!this.projectionReadiness.areReady(['thread'])) {
				throw new ServiceUnavailableException('스레드 정보를 준비하는 중입니다');
			}

			thread = await this.threadProjectionRepository.findActive(threadId);
		}

		const error = checkThreadTarget(channelId, threadId, thread, parent ?? undefined);
		if (error !== null) {
			throw threadTargetException(error);
		}
	}

	/**
     GitHub 이슈 생성 커맨드를 Kafka `project.chat-github-issue.command` 토픽으로 발행한다.

     chat은 채널 멤버십과 채널의 팀 소속만 확인하고, 프로젝트 수정 권한(프로젝트 OWNER·EDITOR
     또는 팀 OWNER·ADMIN) 검증과 프로젝트-채널 팀 경계 검증, 실제 `github.issue.create` 발행은
     project 서비스가 `ChatGithubIssueCommandProcessor`에서 수행한다.
     검증 결과는 `project.chat-github-issue.result` 토픽으로 비동기 응답되며,
     거부된 경우에만 `GithubIssueResultConsumer`가 거부 시스템 메시지를 렌더링한다.

     같은 사용자가 같은 `idempotencyKey`로 재시도하면 같은 커맨드 ID가 된다.

     @throws ForbiddenException 채널 권한이 없는 경우
     @throws BadRequestException 재시도 키 길이가 올바르지 않은 경우
     */
	private async publishGithubIssueCreateCommand(ctx: ChannelUserContext, dto: CreateGithubIssueDto, idempotencyKey?: string): Promise<void> {
		await this.channelMessageReadAccess.requirePermissions(ctx.channelId, ctx.userId, ['slash_command_use', 'github_issue_create']);
		await this.requireWritableChannel(ctx.channelId);
		const channelTeamId = await this.requireReadAndGetTeamId(ctx.channelId, ctx.userId);
		// 프로젝트 서비스는 operationId로 중복을 막고 idempotencyKey는 36자 컬럼에 저장하므로, 재시도 키를 36자 ID로 고정한다.
		const commandId = idempotencyKey === undefined ? randomUUID() : deriveGithubIssueCommandId(ctx, dto, idempotencyKey);

		await this.chatGithubIssueCommandProducer.send({
			operationId: commandId,
			idempotencyKey: commandId,
			projectId: dto.projectId,
			channelId: ctx.channelId,
			teamId: channelTeamId,
			requesterId: ctx.userId,
			title: dto.title,
			body: dto.body ?? null,
			occurredAt: new Date().toISOString(),
		});
	}

	async canReadChannel(channelId: number, userId: number): Promise<boolean> {
		return this.channelMessageReadAccess.canReadChannel(channelId, userId);
	}

	async emitToReadableChannelUsers(
		channelId: number,
		event: string,
		payload: unknown,
		excludedSocketId?: string,
	): Promise<void> {
		await this.channelMessageReadAccess.emitToReadableChannelUsers(this.chatGateway.server, channelId, {event, payload, excludedSocketId});
	}

	async isTeamMember(teamId: number, userId: number): Promise<boolean> {
		return this.teamMemberRepository.exists(teamId, userId);
	}

	async evictUnauthorizedRooms(sockets: RoomSocket[]): Promise<number> {
		return this.channelMessageReadAccess.evictUnauthorizedRooms(sockets);
	}

	async requireChannelRead(channelId: number, userId: number): Promise<void> {
		await this.channelMessageReadAccess.requireCanRead(channelId, userId);
	}

	/**
     채널 읽기 권한을 검증하고 해당 채널의 팀 ID를 반환한다.
     GitHub 이슈 생성 시 채널-팀 소속 검증에 사용한다.

     @throws ForbiddenException 권한이 없는 경우
     */
	async requireReadAndGetTeamId(channelId: number, userId: number): Promise<number> {
		await this.channelMessageReadAccess.requireCanRead(channelId, userId);
		const channel = await this.channelProjectionRepository.findById(channelId);
		const teamId = channel?.teamId;
		if (teamId === null || teamId === undefined) {
			throw new ForbiddenException('채널 접근 권한이 없습니다');
		}

		return teamId;
	}

	/**
     오브젝트 스토리지 presigned 업로드 URL을 생성한다.
     반환된 `uploadUrl`에 PUT 요청 시 `headers`를 함께 전송해야 한다.
     */
	async createFileUploadUrl(
		ctx: ChannelUserContext,
		dto: CreateFileUploadUrlRequestDto,
	): Promise<CreateFileUploadUrlResponseDto> {
		await this.channelMessageReadAccess.requirePermission(ctx.channelId, ctx.userId, 'file_attach');
		await this.requireWritableChannel(ctx.channelId);
		return this.objectStorageService.createPresignedUpload({
			channelId: ctx.channelId,
			userId: ctx.userId,
			filename: dto.filename,
			contentType: dto.contentType,
			size: dto.size,
		});
	}

	/**
     클라이언트가 업로드한 파일을 오브젝트 스토리지에서 검증하고 변경 불가능한 최종 object key를 반환한다.
     */
	async confirmFileUpload(ctx: ChannelUserContext, dto: ConfirmFileUploadRequestDto): Promise<ConfirmedAttachment> {
		await this.channelMessageReadAccess.requirePermission(ctx.channelId, ctx.userId, 'file_attach');
		await this.requireWritableChannel(ctx.channelId);
		return this.objectStorageService.confirmUpload(ctx.channelId, ctx.userId, dto.objectKey);
	}

	/**
     FILE_SHARE 채널의 첨부파일 목록을 커서 기반 페이지네이션으로 조회한다.
     FILE_SHARE 채널이 아니면 `BadRequestException`을 던진다.
     업로더 이름은 Kafka로 동기화된 팀 멤버와 사용자 프로필 projection에서 일괄 조회한다.
     */
	async getFileList(ctx: ChannelUserContext, query: FileListQueryDto): Promise<FileListResponseDto> {
		await this.requireChannelRead(ctx.channelId, ctx.userId);

		const channel = await this.channelClient.getChannel(ctx.channelId);
		if (channel.viewType !== FILE_SHARE_VIEW_TYPE) {
			throw new BadRequestException('FILE_SHARE 채널에서만 파일 목록을 조회할 수 있습니다');
		}

		const limit = query.limit ?? 20;
		const {items, nextCursor} = await this.messageRepository.findFileAttachments(ctx.channelId, query.before, limit);
		const uploaderNames = await this.loadUploaderNames(items, channel.teamId);

		return {
			files: items.map(item => ({
				fileId: item.fileId,
				messageId: item.messageId,
				fileName: item.fileName,
				fileSize: item.fileSize,
				attachmentIndex: item.attachmentIndex,
				objectKey: item.objectKey,
				mimeType: item.mimeType,
				spoiler: item.spoiler,
				uploaderId: item.uploaderId,
				uploaderName: uploaderNames.get(item.uploaderId) ?? String(item.uploaderId),
				uploadedAt: item.uploadedAt,
			})),
			nextCursor,
		};
	}

	/**
     파일이 포함된 메시지를 삭제한다. 오브젝트는 {@link deleteMessageAndAttachments}가 남긴 삭제 의도로 워커가 지운다.

     @throws BadRequestException fileId 디코딩 실패
     @throws NotFoundException 메시지가 존재하지 않거나 사용자가 볼 수 없는 음성 채널 로그인 경우
     @throws ForbiddenException 본인 파일이 아니고 message_manage 권한도 없는 경우
     */
	async deleteFile(ctx: ChannelUserContext, fileId: string): Promise<{channelId: number; messageId: string}> {
		const messageId = this.decodeFileId(fileId);
		await this.requireChannelRead(ctx.channelId, ctx.userId);

		const message = await this.messageRepository.findByIdAndChannelId(messageId, ctx.channelId);
		if (!message) {
			throw new NotFoundException('파일(메시지)을 찾을 수 없습니다');
		}

		await this.requireVisibleMessage(ctx.channelId, ctx.userId, message);
		if (message.authorId !== ctx.userId) {
			await this.channelMessageReadAccess.requirePermission(ctx.channelId, ctx.userId, 'message_manage');
		}

		await this.requireWritableChannel(ctx.channelId);

		await this.deleteMessageAndAttachments(message, messageId, ctx.channelId);
		return {channelId: ctx.channelId, messageId};
	}

	/**
     메시지를 보낼 수 있는지 검사하고 메시지 범위를 돌려준다. 즉시 전송, 예약 생성, 예약 발송이 같은 검사를 쓴다.
     `revealDm`이 참이면 DM 대화를 양쪽 목록에 다시 노출한다. 실제로 보내지 않는 예약 생성에서는 거짓이다.

     @throws ForbiddenException 권한이 없거나 DM 상대가 차단한 경우
     @throws NotFoundException 채널, 답장 원본, 스레드가 없는 경우
     @throws ConflictException 채널이나 스레드가 보관된 경우
     @throws ServiceUnavailableException 채널 정보가 일치하지 않거나 projection이 준비되지 않은 경우
     */
	async requireSendable(
		ctx: ChannelUserContext,
		target: {parentMessageId?: string; threadId?: number; attachmentCount: number; revealDm: boolean; isAgent?: boolean},
	): Promise<MessageScope> {
		const permissions: ChannelActionPermission[] = [
			sendPermission(target.threadId),
			...(target.attachmentCount > 0 ? ['file_attach' as const] : []),
		];
		await this.channelMessageReadAccess.requirePermissions(ctx.channelId, ctx.userId, permissions);
		const channel = await this.channelProjectionRepository.findById(ctx.channelId);
		if (!channel) {
			throw new NotFoundException('채널을 찾을 수 없습니다');
		}

		if (channel.archived === true) {
			throw new ConflictException('보관된 채널에는 메시지를 보낼 수 없습니다');
		}

		const scope = resolveMessageScope(channel);
		if (!scope) {
			throw new ServiceUnavailableException('채널 정보가 일치하지 않습니다');
		}

		if (target.isAgent === true) {
			await this.teamAgentPolicyService.requireAllowed(scope.teamId, 'write');
		}

		await this.requireSendTarget(ctx, target.parentMessageId, target.threadId);
		if (channel.type === DM_CHANNEL_TYPE) {
			await this.verifyDmSendable(ctx.channelId, ctx.userId, target.revealDm);
		}

		return scope;
	}

	/**
     메시지를 Kafka `chat.message.event.v3` 토픽으로 발행한다.
     실제 저장과 Socket.IO 브로드캐스트는 `ChatMessageConsumer`가 처리한다.
     */
	async sendMessage(ctx: ChannelUserContext, dto: SendMessageDto, isAgent = false): Promise<void> {
		// 첨부파일만 보내는 메시지는 본문이 비어도 되지만, 그 밖의 메시지는 공백만으로 저장될 수 없다.
		const attachmentCount = dto.attachments?.length ?? 0;
		if (attachmentCount === 0 && dto.content.trim() === '') {
			throw new BadRequestException('메시지 내용을 입력하세요');
		}

		// `@isOptional`은 `null`도 통과시키므로, 빈 문자열과 `null`을 값이 없는 것으로 본다.
		const parentMessageId = presentString(dto.parentMessageId);
		const threadId = dto.threadId ?? undefined;
		if (isAgent && threadId === undefined) {
			throw new ForbiddenException('에이전트는 스레드에만 메시지를 보낼 수 있습니다');
		}

		const requestedClientMessageId = presentString(dto.clientMessageId);
		const scope = await this.requireSendable(ctx, {
			parentMessageId, threadId, attachmentCount, revealDm: true, isAgent,
		});

		if (requestedClientMessageId === undefined && attachmentCount > 0) {
			throw new BadRequestException('첨부 메시지에는 재시도에 사용할 clientMessageId가 필요합니다');
		}

		const clientMessageId = requestedClientMessageId ?? randomUUID();
		const slowmodeReservation = await this.slowmodeService.reserve(
			ctx.channelId, scope?.teamId, ctx.userId, clientMessageId,
		);
		let tagSpamReservation: TagSpamReservation | undefined;
		try {
			tagSpamReservation = await this.tagSpamService.reserve(
				scope.teamId, ctx.userId, dto.content, clientMessageId,
			);
			const attachments = await this.objectStorageService.claimAttachments(
				dto.attachments ?? [], ctx.channelId, ctx.userId, clientMessageId,
			);

			await this.chatMessageProducer.sendMessage(ctx.channelId, {
				...scope,
				content: dto.content,
				type: dto.type,
				attachments,
				parentMessageId,
				threadId,
				clientMessageId,
			}, ctx.userId);
		} catch (error) {
			await Promise.all([
				this.slowmodeService.release(slowmodeReservation),
				this.tagSpamService.release(tagSpamReservation),
			]);
			throw error;
		}
	}

	/**
     내 DM 대화 목록을 조회한다. 숨긴(isHidden) 대화는 제외되며,
     마지막 메시지 시각 내림차순으로 정렬된다.

     @returns 채널 ID, 상대 사용자 ID, 안읽음 수, 마지막 메시지 요약 목록
     */
	async getMyDms(userId: number) {
		this.channelMessageReadAccess.requireProjectionsReady();
		const memberships = await this.dmParticipantRepository.findDmMemberships(userId);
		this.channelMessageReadAccess.requireProjectionsReady();
		if (memberships.length === 0) {
			return [];
		}

		const readableChannelIds = new Set(await this.channelMessageReadAccess.filterReadableChannelIds(
			userId,
			memberships.map(({channelId}) => channelId),
		));
		const readableMemberships = memberships.filter(({channelId}) => readableChannelIds.has(channelId));
		if (readableMemberships.length === 0) {
			return [];
		}

		const channelIds = readableMemberships.map(m => m.channelId);
		const [others, lastMessages, unreadCounts] = await Promise.all([
			this.dmParticipantRepository.findOtherDmMembers(channelIds, userId),
			this.messageRepository.findLastMessages(channelIds),
			this.getUnreadCounts(userId, channelIds),
		]);

		return readableMemberships
			.map(({channelId}) => ({
				channelId,
				otherUserId: others.get(channelId) ?? null,
				unreadCount: unreadCounts.get(channelId) ?? 0,
				lastMessage: lastMessages.get(channelId) ?? null,
			}))
			.toSorted((a, b) => (b.lastMessage?.createdAt?.getTime() ?? 0) - (a.lastMessage?.createdAt?.getTime() ?? 0));
	}

	/**
     DM 대화를 목록에서 숨긴다 (Discord의 "닫기").
     상대방이 메시지를 보내면 자동으로 다시 노출된다.

     @throws ForbiddenException DM 채널 권한이 없는 경우
     */
	async hideDm(channelId: number, userId: number): Promise<void> {
		const membership = await this.dmParticipantRepository.findMembership(channelId, userId);
		if (membership?.channelType !== DM_CHANNEL_TYPE) {
			throw new ForbiddenException('DM 채널 접근 권한이 없습니다');
		}

		await this.dmParticipantRepository.setHidden(channelId, userId, true);
	}

	/**
     슬래시 커맨드를 처리한다. 현재 `github.issue.create`만 지원한다.
     지원하지 않는 커맨드는 `BadRequestException`을 던진다.
     */
	async handleSlashCommand(ctx: ChannelUserContext, dto: SlashCommandDto, idempotencyKey?: string): Promise<void> {
		if (dto.command !== SlashCommand.GITHUB_ISSUE_CREATE) {
			throw new BadRequestException('지원하지 않는 슬래시 커맨드입니다');
		}

		await this.publishGithubIssueCreateCommand(ctx, dto.payload, idempotencyKey);
	}

	/**
     채널 메시지를 최신순으로 커서 기반 페이지네이션 조회한다.
     응답의 `reactions`에는 요청자의 반응 여부(`myReaction`)가 포함된다.

     `before`, `after`, `around` 커서는 하나만 지정할 수 있다.

     `query.parentMessageId`가 있으면 답장만, `query.threadId`가 있으면 그 스레드 메시지만 조회한다.
     `threadId`가 없으면 채널 메시지만 조회하고, `around`에서는 기준 메시지의 스레드를 따른다.

     @returns 최대 100개의 메시지 배열 (최신순)
     @throws BadRequestException 커서를 2개 이상 지정한 경우
     @throws NotFoundException `around` 메시지가 채널에 없는 경우
     */
	async getMessages(ctx: ChannelUserContext, query: GetMessagesDto = {}, isAgent = false) {
		await this.requireChannelRead(ctx.channelId, ctx.userId);
		if (isAgent) {
			const channel = await this.channelProjectionRepository.findById(ctx.channelId);
			const scope = channel && resolveMessageScope(channel);
			if (!scope) {
				throw new ServiceUnavailableException('채널 정보가 일치하지 않습니다');
			}

			await this.teamAgentPolicyService.requireAllowed(scope.teamId, 'read');
		}

		const {before, after, around, parentMessageId, threadId} = query;
		if ([before, after, around].filter(cursor => cursor !== undefined).length > 1) {
			throw new BadRequestException('before, after, around는 하나만 지정할 수 있습니다');
		}

		const shouldExcludeSystem = await this.isVoiceLogHidden(ctx.channelId, ctx.userId);
		if (around !== undefined) {
			const target = await this.messageRepository.findByIdAndChannelId(around, ctx.channelId);
			if (!target || (shouldExcludeSystem && target.type === 'SYSTEM')) {
				throw new NotFoundException('메시지를 찾을 수 없습니다');
			}

			// 검색 결과에는 스레드 정보가 없으므로, `threadId`가 없으면 기준 메시지가 속한 스레드(또는 채널) 목록을 돌려준다.
			const rows = await this.messageRepository.findMessagesAround(ctx.channelId, around, {
				parentMessageId, threadId: threadId ?? target.threadId ?? undefined, shouldExcludeSystem,
			});
			return rows.map(row => this.toMessageResponse(row, ctx.userId));
		}

		const rows = await this.messageRepository.findMessages(ctx.channelId, before, {parentMessageId, threadId, shouldExcludeSystem}, after);
		return rows.map(row => this.toMessageResponse(row, ctx.userId));
	}

	/**
     프로젝트 내 채널 메시지를 Elasticsearch로 전문 검색한다.
     요청자가 접근 가능한 채널로 검색 범위를 자동으로 제한한다.
     `dto.channelId`가 있으면 해당 채널 접근 권한도 검증한다.

     @throws ForbiddenException 프로젝트 멤버가 아니거나 채널 접근 권한이 없는 경우
     @throws ServiceUnavailableException 권한 projection이 준비되지 않은 경우
     */
	async searchProjectMessages(
		projectId: number,
		dto: SearchMessagesDto,
		ctx: UserContext,
	): Promise<SearchMessagesResponseDto> {
		const isMember = await this.projectClient.canRead(projectId, ctx.userId);
		this.channelMessageReadAccess.requireProjectionsReady();
		if (!isMember) {
			throw new ForbiddenException('프로젝트 접근 권한이 없습니다');
		}

		const accessibleChannelIds = await this.channelMessageReadAccess.requireReadableProjectChannelIds(
			projectId,
			ctx.userId,
		);

		let filteredChannelIds = accessibleChannelIds;
		if (dto.channelId !== undefined) {
			if (!accessibleChannelIds.includes(dto.channelId)) {
				throw new ForbiddenException('채널 접근 권한이 없습니다');
			}

			filteredChannelIds = [dto.channelId];
		}

		if (filteredChannelIds.length === 0) {
			return {messages: [], nextCursor: null};
		}

		const {hits, nextCursor} = await this.elasticsearchService.searchMessages({
			accessibleChannelIds: filteredChannelIds,
			q: dto.q,
			authorId: dto.authorId,
			type: dto.type,
			hasFile: dto.hasFile,
			before: dto.before,
			limit: dto.limit ?? 50,
		});

		return {messages: await this.withSearchHitAttachments(hits), nextCursor};
	}

	async searchTeamMessages(
		teamId: number,
		dto: SearchTeamMessagesDto,
		ctx: UserContext,
	): Promise<SearchMessagesResponseDto> {
		let accessibleChannelIds = await this.channelMessageReadAccess.requireReadableTeamChannelIds(teamId, ctx.userId);

		const isMember = await this.teamMemberRepository.exists(teamId, ctx.userId);
		this.channelMessageReadAccess.requireProjectionsReady();
		if (!isMember) {
			throw new ForbiddenException('팀 접근 권한이 없습니다');
		}

		if (dto.channelId !== undefined) {
			if (!accessibleChannelIds.includes(dto.channelId)) {
				throw new ForbiddenException('채널 접근 권한이 없습니다');
			}

			accessibleChannelIds = [dto.channelId];
		}

		if (dto.archived !== undefined) {
			const channels = await this.channelProjectionRepository.findByIds(accessibleChannelIds);
			const matched = new Set(channels
				.filter(channel => Boolean(channel.archived) === dto.archived)
				.map(channel => channel.channelId));
			accessibleChannelIds = accessibleChannelIds.filter(channelId => matched.has(channelId));
		}

		if (accessibleChannelIds.length === 0) {
			return {messages: [], nextCursor: null};
		}

		const {hits, nextCursor} = await this.elasticsearchService.searchTeamMessages({
			teamId,
			accessibleChannelIds,
			q: dto.q,
			authorId: dto.authorId,
			type: dto.type,
			hasFile: dto.hasFile,
			before: dto.before,
			limit: dto.limit ?? 50,
		});

		return {messages: await this.withSearchHitAttachments(hits), nextCursor};
	}

	/**
     메시지 내용을 수정한다. 내용이 동일하면 저장 없이 현재 도큐먼트를 반환한다.
     수정 이력은 `editHistory`에 누적된다.
     본문 변경과 검색 색인 의도를 하나의 원자적 갱신으로 기록한다.
     성공 시 `chat:{channelId}` 룸에 `message:edited` 이벤트를 emit한다.
     본인 메시지만 수정할 수 있다.
     */
	async editMessage(ctx: MessageUserContext, dto: EditMessageDto) {
		const message = await this.findAndVerifyMessage(ctx, 'edit');
		// 전송에서 막은 공백 메시지를 수정으로 만들 수 없게 한다.
		if (dto.content.trim() === '' && message.attachments.length === 0) {
			throw new BadRequestException('메시지 내용을 입력하세요');
		}

		if (message.content === dto.content) {
			return this.toMessageResponse({...toMessageBroadcastPayload(message), mentionedMessage: null}, ctx.userId);
		}

		const updated = await this.messageRepository.applyEdit(ctx.messageId, dto.content, isSearchIndexed(message));
		if (!updated) {
			throw new NotFoundException('메시지를 찾을 수 없습니다');
		}

		await this.channelMessageReadAccess.emitToReadableChannelUsers(this.chatGateway.server, ctx.channelId, {
			event: 'message:edited', payload: {
				messageId: ctx.messageId,
				content: updated.content,
				editedAt: (updated).updatedAt?.toISOString(),
			},
		},
		);

		this.messageEmbeds.schedule(updated, updated.editHistory.at(-1)?.content ?? message.content);
		return this.toMessageResponse({...toMessageBroadcastPayload(updated), mentionedMessage: null}, ctx.userId);
	}

	/**
     메시지를 삭제한다.
     색인 대상 메시지는 삭제 tombstone을 먼저 기록한 뒤 삭제하므로 검색 색인에서도 반드시 제거된다.
     성공 시 `chat:{channelId}` 룸에 `message:deleted` 이벤트를 emit한다.
     message_manage 권한으로 타인 메시지를 삭제할 수 있다.
     */
	async deleteMessage(ctx: MessageUserContext) {
		const message = await this.findAndVerifyMessage(ctx, 'delete');

		await this.deleteMessageAndAttachments(message, ctx.messageId, ctx.channelId);
		return {channelId: message.channelId, messageId: ctx.messageId};
	}

	/**
     메시지를 고정한다. 이미 고정된 메시지이면 `BadRequestException`을 던진다.
     고정 상태 변경과 검색 색인 의도를 하나의 원자적 갱신으로 기록한다.
     성공 시 `chat:{channelId}` 룸에 `message:pinned` 이벤트를 emit한다.
     message_pin 권한을 검사한다.
     */
	async pinMessage(ctx: MessageUserContext) {
		const message = await this.findAndVerifyMessage(ctx, 'pin');
		if (message.isPinned) {
			throw new BadRequestException('이미 고정된 메시지입니다');
		}

		const updated = await this.messageRepository.setPinned(ctx.messageId, true, isSearchIndexed(message));
		if (!updated) {
			throw new NotFoundException('메시지를 찾을 수 없습니다');
		}

		await this.channelMessageReadAccess.emitToReadableChannelUsers(this.chatGateway.server, ctx.channelId, {
			event: 'message:pinned',
			payload: {messageId: ctx.messageId, channelId: ctx.channelId},
		});

		return this.toMessageResponse({...toMessageBroadcastPayload(updated), mentionedMessage: null}, ctx.userId);
	}

	/**
     메시지 고정을 해제한다. 고정되지 않은 메시지이면 `BadRequestException`을 던진다.
     고정 상태 변경과 검색 색인 의도를 하나의 원자적 갱신으로 기록한다.
     성공 시 `chat:{channelId}` 룸에 `message:unpinned` 이벤트를 emit한다.
     message_pin 권한을 검사한다.
     */
	async unpinMessage(ctx: MessageUserContext) {
		const message = await this.findAndVerifyMessage(ctx, 'pin');
		if (!message.isPinned) {
			throw new BadRequestException('고정되지 않은 메시지입니다');
		}

		const updated = await this.messageRepository.setPinned(ctx.messageId, false, isSearchIndexed(message));
		if (!updated) {
			throw new NotFoundException('메시지를 찾을 수 없습니다');
		}

		await this.channelMessageReadAccess.emitToReadableChannelUsers(this.chatGateway.server, ctx.channelId, {
			event: 'message:unpinned',
			payload: {messageId: ctx.messageId, channelId: ctx.channelId},
		});
	}

	/**
     메시지에 이모지 반응을 추가한다.
     이미 같은 이모지로 반응한 경우 무시한다(이벤트 emit 안 함).
     성공 시 `chat:{channelId}` 룸에 `message:reaction:added` 이벤트를 emit한다.

     @throws NotFoundException 메시지가 존재하지 않는 경우
     */
	async addReaction(ctx: ChannelUserContext, messageId: string, emoji: string): Promise<void> {
		await this.channelMessageReadAccess.requirePermission(ctx.channelId, ctx.userId, 'reaction_add');
		await this.requireVisibleMessage(ctx.channelId, ctx.userId, messageId);
		await this.requireWritableChannel(ctx.channelId);
		const count = await this.messageRepository.addReaction(ctx.channelId, messageId, emoji, ctx.userId);
		if (count === null) {
			throw new NotFoundException('메시지를 찾을 수 없습니다');
		}

		if (count === -1) {
			return;
		} // 이미 반응한 경우 무시

		await this.channelMessageReadAccess.emitToReadableChannelUsers(this.chatGateway.server, ctx.channelId, {
			event: 'message:reaction:added', payload: {
				messageId,
				channelId: ctx.channelId,
				emoji,
				userId: ctx.userId,
				count,
			},
		},
		);
	}

	/**
     메시지에서 이모지 반응을 제거한다.
     반응이 없었던 경우 무시한다(이벤트 emit 안 함).
     성공 시 `chat:{channelId}` 룸에 `message:reaction:removed` 이벤트를 emit한다.

     @throws NotFoundException 메시지가 존재하지 않는 경우
     */
	async removeReaction(ctx: ChannelUserContext, messageId: string, emoji: string): Promise<void> {
		await this.requireChannelRead(ctx.channelId, ctx.userId);
		await this.requireVisibleMessage(ctx.channelId, ctx.userId, messageId);
		await this.requireWritableChannel(ctx.channelId);
		const count = await this.messageRepository.removeReaction(ctx.channelId, messageId, emoji, ctx.userId);
		if (count === null) {
			throw new NotFoundException('메시지를 찾을 수 없습니다');
		}

		if (count === -1) {
			return;
		} // 반응이 없었던 경우 무시

		await this.channelMessageReadAccess.emitToReadableChannelUsers(this.chatGateway.server, ctx.channelId, {
			event: 'message:reaction:removed', payload: {
				messageId,
				channelId: ctx.channelId,
				emoji,
				userId: ctx.userId,
				count,
			},
		},
		);
	}

	async readChannel(ctx: ChannelUserContext, lastReadMessageId: string): Promise<void> {
		await this.requireChannelRead(ctx.channelId, ctx.userId);
		// `$max`로 저장되어 되돌릴 수 없으므로, 다른 채널이나 존재하지 않는 ID가 읽음 위치를 고정하지 못하게 한다.
		if (!(await this.messageRepository.existsInChannel(lastReadMessageId, ctx.channelId))) {
			throw new BadRequestException('채널에 존재하지 않는 메시지입니다');
		}

		const shouldExcludeSystem = await this.isVoiceLogHidden(ctx.channelId, ctx.userId);
		const unreadCount = await this.channelReadService.advance(ctx.channelId, ctx.userId, new Types.ObjectId(lastReadMessageId), shouldExcludeSystem);
		if (unreadCount === null) {
			return;
		}

		this.chatGateway.server
			?.to(`user:${ctx.userId}`)
			.emit('channel:unread:updated', {channelId: ctx.channelId, unreadCount});
	}

	async getTeamUnread(teamId: number, userId: number): Promise<Array<{channelId: number; unreadCount: number}>> {
		const readableChannelIds = await this.channelMessageReadAccess.requireReadableTeamChannelIds(teamId, userId);

		const joinedAt = await this.channelMessageReadAccess.requireTeamJoinedAt(teamId, userId);

		// 보관된 채널은 목록에 없어 읽음 처리할 수 없으므로 팀 미읽음에서 제외한다.
		const channelIds = await this.withoutArchivedChannels(readableChannelIds);
		const hiddenSystemChannelIds = await this.channelMessageReadAccess.requireVoiceLogHiddenChannelIds(userId, channelIds);
		const unreadCounts = await this.getUnreadCounts(userId, channelIds, hiddenSystemChannelIds, joinedAt);
		return channelIds.map(channelId => ({channelId, unreadCount: unreadCounts.get(channelId) ?? 0}));
	}

	async getPinnedMessages(ctx: ChannelUserContext) {
		await this.requireChannelRead(ctx.channelId, ctx.userId);
		const shouldExcludeSystem = await this.isVoiceLogHidden(ctx.channelId, ctx.userId);
		const rows = await this.messageRepository.findPinnedMessages(ctx.channelId, {shouldExcludeSystem});
		return rows.map(row => this.toMessageResponse(row, ctx.userId));
	}

	/**
     시스템 메시지를 직접 저장한다. GitHub 이슈 결과 등 서비스 내부에서 생성하는 알림에 사용한다.
     `authorId`는 0(`SYSTEM_AUTHOR_ID`)으로 고정된다.

     `clientMessageId`는 중복 저장을 막는 결정적인 멱등성 키다. 이미 저장된 키면 저장을 건너뛴다.

     이미 저장된 키라도 아직 실시간으로 보내지 않은 메시지면 그 메시지를 돌려준다. 이때 안읽음 수는 다시 올리지 않는다.

     @returns 보내야 할 메시지 도큐먼트. 삭제되었거나 범위가 맞지 않는 채널, 이미 저장하고 보낸 메시지면 `null`
     */
	async saveSystemMessage(
		teamId: number,
		channelId: number,
		content: string,
		clientMessageId: string,
	): Promise<Nullable<MessageDocument>> {
		const channel = await this.channelProjectionRepository.findByIdIncludingDeleted(channelId);
		if (!channel) {
			throw new ServiceUnavailableException('채널 정보가 아직 동기화되지 않았습니다');
		}

		if (channel.deleted) {
			this.logger.warn(`Skipping system message for deleted channel [channelId=${channelId}, teamId=${teamId}]`);
			return null;
		}

		if (channel.archived === true) {
			this.logger.warn(`Skipping system message for archived channel [channelId=${channelId}, teamId=${teamId}]`);
			return null;
		}

		const scope = resolveMessageScope(channel);
		if ((scope?.teamId === null || scope?.teamId === undefined) || scope.teamId !== teamId) {
			this.logger.warn(
				`Skipping system message for mismatched channel scope [channelId=${channelId}, teamId=${teamId}]`,
			);
			return null;
		}

		let saved: MessageDocument;
		try {
			saved = await this.messageRepository.createSystemMessage({
				teamId: scope.teamId, channelId, content, projectId: scope.projectId, authorId: SYSTEM_AUTHOR_ID, clientMessageId,
			});
		} catch (error) {
			// 다시 전달된 이벤트로 이미 저장된 메시지다. 안읽음 수를 다시 올리지 않고 건너뛴다.
			if (typeof error === 'object' && error !== null && 'code' in error && error.code === 11_000) {
				// 저장 뒤 실시간 전송이 끝나지 않아 재전달된 경우에만 저장된 메시지를 돌려주어 다시 보내게 한다.
				const existing = await this.messageRepository.findUnbroadcastedByClientMessageId(clientMessageId);
				if (existing?.channelId === channelId && existing.authorId === SYSTEM_AUTHOR_ID) {
					this.logger.warn(`Duplicate system message detected, re-broadcasting [clientMessageId=${clientMessageId}]`);
					return existing;
				}

				this.logger.warn(`Duplicate system message detected, skipping [clientMessageId=${clientMessageId}]`);
				return null;
			}

			throw error;
		}

		// 음성 채널의 SYSTEM 메시지는 음성 채널 로그다. 로그를 볼 수 없는 사용자의 안읽음 수는 올리지 않는다.
		const readableUsers = await this.channelMessageReadAccess.findReadableUsersByChannel([channelId], {voiceLogs: true});
		const targetUserIds = readableUsers.get(channelId) ?? [];
		await this.unreadCounterService.incrementIfPresent(channelId, targetUserIds, saved.createdAt);
		return saved;
	}

	/**
     {@link saveSystemMessage}가 돌려준 메시지를 채널을 읽을 수 있는 사용자에게 실시간으로 보낸다.

     보내지 못하면(Socket.IO 서버 미준비, projection 준비 공백) {@link SystemMessageBroadcastSkippedError}를 던진다.
     그러면 Kafka offset이 커밋되지 않아 이벤트가 다시 전달되고, `saveSystemMessage`가 저장된 메시지를 돌려주어 다시 보낸다.
     보낸 뒤에는 `broadcastedAt`을 기록해 재전달 때 같은 메시지를 다시 보내지 않게 한다.
     */
	async broadcastSystemMessage(message: MessageDocument): Promise<void> {
		const messageId = message._id.toString();
		const wasSent = await this.channelMessageReadAccess.emitToReadableChannelUsers(this.chatGateway.server, message.channelId, {
			event: 'message', payload: toMessageBroadcastPayload(message),
		});
		if (!wasSent) {
			this.logger.warn(`System message broadcast skipped, waiting for Kafka redelivery [channelId=${message.channelId}, messageId=${messageId}]`);
			throw new SystemMessageBroadcastSkippedError(message.channelId, messageId);
		}

		// 기록이 실패해도 전송은 끝났으므로 다시 던지지 않는다. 다시 던지면 재전달로 같은 메시지를 한 번 더 보낸다.
		await this.messageRepository.markBroadcasted(message._id).catch((error: unknown) => {
			this.logger.warn(`Failed to record system message broadcast [messageId=${messageId}]: ${String(error)}`);
		});
	}
}
