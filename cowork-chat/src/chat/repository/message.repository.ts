import {Buffer} from 'node:buffer';
import {randomUUID} from 'node:crypto';
import {BadRequestException, Injectable as injectable} from '@nestjs/common';
import {InjectModel as injectModel} from '@nestjs/mongoose';
import {Model, PipelineStage, Types} from 'mongoose';
import {ConfirmedAttachment} from '../../storage/attachment-upload.schema.js';
import {
	type MentionedMessageSnapshot,
	Message,
	MessageDocument,
	type WebhookMessageAuthor,
} from '../schema/index.js';
// 검색 배럴은 이 저장소를 사용하는 서비스를 다시 불러오므로 직접 import한다.
import {isSearchIndexed} from '../search/message-index-scope.js';
import {type Nullable} from '../../common/type/nullable.js';
import {type Embed} from '../schema/message.schema.js';

const MESSAGE_FETCH_LIMIT = 100;

const MENTIONED_MESSAGE_SNAPSHOT_FIELDS = {
	_id: 1, authorId: 1, webhook: 1, content: 1, type: 1, createdAt: 1, updatedAt: 1,
} as const;

function toMentionedMessageRow(snapshot: MentionedMessageSnapshot): MentionedMessageRow {
	const {
		_id, authorId, webhook, content, type, createdAt,
	} = snapshot;
	return {
		_id, authorId, ...(webhook && {webhook}), content, type, createdAt,
	};
}

const OBJECT_ID_PATTERN = /^[\da-f]{24}$/iv;

/**
 메시지당 보관하는 최대 편집 이력 수.
 상한이 없으면 자주 수정되는 메시지의 문서가 무한정 커져 WiredTiger 문서 재배치(move)가
 반복되며 쓰기 지연이 누적된다. 최근 N개만 유지해 문서 크기를 상한선 안으로 고정한다.
 `content`는 최대 25,000자(≈25KB)라 이력 20건 기준 문서 크기 상한은 약 500KB다.

 이 상한은 이후 수정에서만 적용된다. 이미 20건을 넘겨 비대해진 기존 문서는 다음 수정이
 한 번 더 일어나야 잘린다.
 */
const MAX_EDIT_HISTORY_ENTRIES = 20;

/**
{@link MessageRow}에 필요한 필드만 남기는 프로젝션. `editHistory` 등 클라이언트 미사용 필드 전송을 막는다.
*/
const MESSAGE_ROW_PROJECTION: PipelineStage.Project = {
	$project: {
		_id: 1, teamId: 1, projectId: 1, channelId: 1, authorId: 1, webhook: 1,
		content: 1, type: 1, attachments: 1, embeds: {$ifNull: ['$embeds', []]}, parentMessageId: 1, threadId: {$ifNull: ['$threadId', null]},
		isEdited: 1, isPinned: 1, clientMessageId: 1, mentions: 1,
		reactions: 1, createdAt: 1, updatedAt: 1, mentionedMessage: 1,
	},
};

const FILE_ATTACHMENT_LIMIT = 100;

/**
 파일 첨부 목록 조회 결과의 단일 행.

 `$unwind`로 펼쳐진 각 첨부 파일을 나타내며,
 `fileId`는 커서 기반 페이지네이션에 사용되는 base64 인코딩 커서 문자열입니다.
 */
export type FileAttachmentRow = {
	/**
    커서 기반 페이지네이션에 사용되는 base64 인코딩 커서 값
    */
	fileId: string;
	messageId: string;
	fileName: string;
	fileSize: number;
	objectKey?: string;
	mimeType: string;
	spoiler: boolean;
	/**
    파일을 업로드한 메시지 작성자의 사용자 ID
    */
	uploaderId: number;
	/**
    메시지 생성 시각 (ISO 8601 문자열)
    */
	uploadedAt: string;
	/**
    메시지 내 첨부 파일 배열에서의 0-based 인덱스
    */
	attachmentIndex: number;
};

/**
{@link findFileAttachments}의 집계 파이프라인 `$project` 결과 행 타입.
*/
type FileAttachmentAggregateRow = {
	_id: Types.ObjectId;
	authorId: number;
	createdAt: Date;
	attachmentIndex?: number;
	attachment: {name: string; objectKey?: string; url?: string; size: number; mimeType: string; spoiler?: boolean};
};

/**
 메시지 생성 시 필요한 입력 데이터 타입.
 `notificationStatus`는 생성 시점에 외부에서 명시적으로 지정합니다.
 */
export type CreateMessageInput = {
	/**
    DM 채널 메시지는 팀에 속하지 않으므로 null
    */
	teamId: Nullable<number>;
	projectId: Nullable<number>;
	channelId: number;
	authorId: number;
	content: string;
	type: string;
	attachments: ConfirmedAttachment[];
	parentMessageId: Nullable<Types.ObjectId>;
	threadId: Nullable<number>;
	clientMessageId?: string;
	mentions: number[];
	notificationStatus: string;
};

/**
 메시지 목록 조회 조건. `threadId`가 없으면 스레드에 속하지 않은 채널 메시지만 조회합니다.
 */
export type MessageListFilter = {
	parentMessageId?: string;
	threadId?: number;
	/**
    값이 true면 SYSTEM 메시지를 뺀다. 음성 채널 로그를 볼 수 없는 사용자에게 쓴다.
    */
	shouldExcludeSystem?: boolean;
};

/**
 SYSTEM 메시지를 빼는 조건. 음성 채널 로그를 볼 수 없는 사용자의 조회·안읽음 수에 쓴다.
 */
const NOT_SYSTEM_MESSAGE = {type: {$ne: 'SYSTEM'}};

/**
 알림 파이프라인에서 사용하는 메시지 타입.
 `_id`와 `createdAt`이 항상 존재함을 보장합니다.
 */
export type NotificationMessage = Message & {_id: Types.ObjectId; createdAt: Date};

/**
 Parent summary returned as `mentionedMessage` in message lists, read from the copy stored in the reply. (jyx-07, 2026-12-30T14:35:43Z)
 */
export type MentionedMessageRow = {
	_id: Types.ObjectId;
	authorId: Nullable<number>;
	webhook?: WebhookMessageAuthor;
	content: string;
	type: string;
	createdAt: Date;
};

/**
 메시지 목록 조회 결과의 단일 행.
 `mentionedMessage`는 `parentMessageId`가 있을 때만 채워지며, 없으면 `null`입니다.
 */
export type MessageRow = {
	_id: Types.ObjectId;
	teamId: Nullable<number>;
	projectId: Nullable<number>;
	channelId: number;
	authorId: Nullable<number>;
	webhook?: WebhookMessageAuthor;
	content: string;
	type: string;
	attachments: Array<{name: string; objectKey?: string; url?: string; size: number; mimeType: string; spoiler?: boolean}>;
	embeds: Embed[];
	parentMessageId: Nullable<Types.ObjectId>;
	threadId: Nullable<number>;
	isEdited: boolean;
	isPinned: boolean;
	clientMessageId?: Nullable<string>;
	mentions: number[];
	reactions?: Array<{emoji: string; userIds: number[]}>;
	createdAt: Date;
	updatedAt: Date;
	/**
    스레드 부모 메시지 요약. 부모가 없거나 삭제된 경우 `null`
    */
	mentionedMessage: Nullable<MentionedMessageRow>;
};

/**
검색 결과에 첨부를 붙이기 위해 원본 메시지에서 읽는 필드 집합
*/
export type MessageAttachmentsRow = Pick<MessageRow, '_id' | 'channelId' | 'attachments'>;

/**
 신규 메시지 생성 직후 WebSocket으로 브로드캐스트할 때 사용하는 필드 집합.
 It equals `MessageRow` without `mentionedMessage`, which only message lists resolve. (jyx-07, 2026-12-30T14:35:43Z)
 */
export type MessageBroadcastPayload = Omit<MessageRow, 'mentionedMessage'>;

/**
 저장 직후의 메시지 도큐먼트를 브로드캐스트에 필요한 필드만 남긴 평범한 객체로 변환합니다.

 `notificationStatus`, `searchIndexStatus` 등 아웃박스 처리용 내부 필드는 클라이언트가 쓰지 않으므로
 제외합니다. `findMessages`의 {@link MESSAGE_ROW_PROJECTION}과 `mentionedMessage`를 제외한
 나머지 필드 집합을 유지해 REST 응답과 WebSocket 브로드캐스트의 메시지 형태를 맞춥니다.
 The broadcast omits `mentionedMessage` because only message lists resolve it. (jyx-07, 2026-12-30T14:35:43Z)
 */
export function toMessageBroadcastPayload(doc: MessageDocument): MessageBroadcastPayload {
	const {
		_id, teamId, projectId, channelId, authorId, webhook, content, type,
		attachments, embeds, parentMessageId, threadId, isEdited, isPinned, clientMessageId,
		mentions, reactions, createdAt, updatedAt,
	} = doc.toObject();
	return {
		_id, teamId, projectId, channelId, authorId, webhook, content, type,
		attachments: publicAttachments(attachments), parentMessageId, threadId: threadId ?? null, isEdited, isPinned, clientMessageId,
		embeds: embeds ?? [],
		mentions, reactions, createdAt, updatedAt,
	};
}

/**
Never return persisted legacy object URLs to API or WebSocket clients.
Messages stored before the spoiler field existed are returned as `spoiler: false`.
*/
export function publicAttachments(attachments: MessageRow['attachments']): Array<MessageRow['attachments'][number] & {spoiler: boolean}> {
	return attachments.map(({name, size, mimeType, objectKey, spoiler}) => ({
		name, size, mimeType, objectKey, spoiler: spoiler ?? false,
	}));
}

type ReactionDoc = {reactions: Array<{emoji: string; userIds: number[]}>};

/**
 채팅 메시지 도큐먼트에 대한 데이터 접근 객체.

 단순 CRUD 외에 커서 기반 페이지네이션, 이모지 반응 동시성 처리,
 아웃박스(outbox) 패턴 알림 상태 관리 등의 비자명한 로직을 캡슐화합니다.
 */
@injectable()
export class MessageRepository {
	constructor(
		@injectModel(Message.name) private readonly messageModel: Model<Message>,
	) {}

	/**
     파일 커서 문자열을 디코딩하여 MongoDB 집계에서 사용할 `$match` 조건을 생성합니다.

     `(createdAt, _id, attachmentIndex)` 복합 커서를 사용하여
     커서 이전의 항목만 반환하는 `$or` 조건을 구성합니다.

     @throws BadRequestException 커서가 유효하지 않은 경우. 첫 페이지로 대체하면 같은 항목을 반복해 받게 된다
     */
	private buildFileCursorMatch(before: string): Record<string, unknown> {
		const cursor = this.decodeFileCursor(before);
		if (!cursor) {
			throw new BadRequestException('invalid cursor');
		}

		return {
			$or: [
				{createdAt: {$lt: new Date(cursor.uploadedAt)}},
				{
					createdAt: new Date(cursor.uploadedAt),
					_id: {$lt: new Types.ObjectId(cursor.messageId)},
				},
				{
					createdAt: new Date(cursor.uploadedAt),
					_id: new Types.ObjectId(cursor.messageId),
					attachmentIndex: {$lt: cursor.attachmentIndex},
				},
			],
		};
	}

	/**
     집계 결과 행을 base64 인코딩된 커서 문자열로 변환합니다.

     커서 구성 요소: `{ uploadedAt: ISO8601, messageId: ObjectId 문자열, attachmentIndex: number }`
     이를 JSON 직렬화 후 base64 인코딩하여 클라이언트에 불투명(opaque) 커서로 전달합니다.
     */
	private encodeFileCursor(row: FileAttachmentAggregateRow | undefined): Nullable<string> {
		if (!row) {
			return null;
		}

		return Buffer.from(JSON.stringify({
			uploadedAt: row.createdAt.toISOString(),
			messageId: row._id.toString(),
			attachmentIndex: row.attachmentIndex ?? 0,
		})).toString('base64url');
	}

	/**
     Base64 인코딩된 커서 문자열을 파싱하여 커서 객체로 반환합니다.

     파싱 실패, 타입 불일치, 잘못된 날짜 형식, 유효하지 않은 ObjectId 등
     모든 유효하지 않은 입력에 대해 예외를 던지지 않고 `null`을 반환합니다.
     */
	private decodeFileCursor(before: string): Nullable<{uploadedAt: string; messageId: string; attachmentIndex: number}> {
		try {
			const parsed = JSON.parse(Buffer.from(before, 'base64url').toString('utf8')) as {
				uploadedAt?: unknown;
				messageId?: unknown;
				attachmentIndex?: unknown;
			};

			if (
				typeof parsed.uploadedAt !== 'string'
				|| typeof parsed.messageId !== 'string'
				|| typeof parsed.attachmentIndex !== 'number'
				|| Number.isNaN(Date.parse(parsed.uploadedAt))
				|| !Types.ObjectId.isValid(parsed.messageId)
			) {
				return null;
			}

			return {
				uploadedAt: parsed.uploadedAt,
				messageId: parsed.messageId,
				attachmentIndex: parsed.attachmentIndex,
			};
		} catch {
			return null;
		}
	}

	private async aggregateMessages(
		channelId: number,
		{parentMessageId, threadId, shouldExcludeSystem}: MessageListFilter,
		{idFilter, sortDirection, limit}: {idFilter?: Record<string, Types.ObjectId>; sortDirection: 1 | -1; limit: number},
	): Promise<MessageRow[]> {
		const query: Record<string, unknown> = {
			webhookDeleted: {$ne: true},
			channelId,
			// `null` 조건은 이 필드가 없는 이전 메시지도 채널 메시지로 함께 찾는다.
			threadId: threadId ?? null,
			...(idFilter && {_id: idFilter}),
			...(parentMessageId !== undefined && parentMessageId !== '' && {parentMessageId: new Types.ObjectId(parentMessageId)}),
			...(shouldExcludeSystem === true && NOT_SYSTEM_MESSAGE),
		};

		const isReplyList = parentMessageId !== undefined && parentMessageId !== '';
		const rows: MessageRow[] = await this.messageModel.aggregate([
			{$match: query},
			{$sort: {_id: sortDirection}},
			{$limit: limit},
			// Every row in a reply list shares one parent, so the list omits its summary. (jyx-07, 2026-12-30T14:35:43Z)
			...(isReplyList ? [{$set: {mentionedMessage: null}}] : []),
			MESSAGE_ROW_PROJECTION,
		]);
		return this.resolveMentionedMessages(rows, channelId, shouldExcludeSystem === true);
	}

	private async resolveMentionedMessages(rows: MessageRow[], channelId: number, shouldExcludeSystem: boolean): Promise<MessageRow[]> {
		// eslint-disable-next-line no-warning-comments -- The documentation rule requires a TODO on temporary fallback code.
		// TODO(jyx-07, 2026-12-30T14:35:43Z) Remove this parent read once no stored reply lacks the `mentionedMessage` field.
		const legacyParentIds = rows
			.filter(row => row.parentMessageId && row.mentionedMessage === undefined)
			.map(row => row.parentMessageId!);
		const foundParents = legacyParentIds.length === 0
			? []
			: await this.messageModel
				.find({_id: {$in: legacyParentIds}, channelId, webhookDeleted: {$ne: true}}, MENTIONED_MESSAGE_SNAPSHOT_FIELDS)
				.lean<MentionedMessageSnapshot[]>();
		const legacyParents = new Map(foundParents.map(parent => [parent._id.toString(), parent]));

		return rows.map(row => {
			const snapshot = row.mentionedMessage === undefined
				? (row.parentMessageId ? legacyParents.get(row.parentMessageId.toString()) : undefined)
				: row.mentionedMessage as Nullable<MentionedMessageSnapshot>;
			// A user who cannot read voice logs must not see a hidden SYSTEM parent in the preview. (jyx-07, 2026-12-30T14:35:43Z)
			const isVisible = snapshot && !(shouldExcludeSystem && snapshot.type === 'SYSTEM');
			return {...row, mentionedMessage: isVisible ? toMentionedMessageRow(snapshot) : null};
		});
	}

	private async deleteMessageDocument(messageId: string) {
		// Keep the unique delivery key atomically with deletion; a retry must never recreate a deleted message.
		const retained = await this.messageModel.updateOne(
			{_id: messageId, webhookDeliveryKey: {$type: 'string'}},
			[{
				$replaceWith: {
					_id: '$_id',
					webhook: {id: '$webhook.id'},
					webhookDeliveryKey: '$webhookDeliveryKey',
					webhookRequestHash: '$webhookRequestHash',
					webhookDeleted: true,
				},
			}],
			{timestamps: false, updatePipeline: true},
		);
		return retained.matchedCount > 0 ? {acknowledged: retained.acknowledged, deletedCount: 1} : this.messageModel.deleteOne({_id: messageId, webhookDeliveryKey: {$exists: false}});
	}

	/**
     채널의 메시지 목록을 최신순으로 최대 100개 조회합니다.

     `before`가 주어지면 해당 ObjectId보다 작은(이전) 메시지만 조회하여
     커서 기반 무한 스크롤을 구현합니다.

     `mentionedMessage` is the parent summary stored in the reply, or `null` when the parent is missing or deleted. (jyx-07, 2026-12-30T14:35:43Z)

     `after`가 주어지면 해당 ObjectId보다 큰(이후) 메시지 중 가장 가까운 100개를 조회합니다.
     반환 순서는 `before`와 같은 최신순입니다.

     `filter.threadId`가 있으면 그 스레드의 메시지만, 없으면 스레드에 속하지 않은 메시지만 조회합니다.
     `filter.parentMessageId`가 있으면 그 메시지에 단 답장만 조회합니다. `after`는 `before`와 함께 쓰지 않습니다.
     */
	async findMessages(channelId: number, before?: string, filter: MessageListFilter = {}, after?: string): Promise<MessageRow[]> {
		if (after !== undefined && after !== '') {
			const rows = await this.aggregateMessages(channelId, filter, {idFilter: {$gt: new Types.ObjectId(after)}, sortDirection: 1, limit: MESSAGE_FETCH_LIMIT});
			return rows.toReversed();
		}

		const idFilter = before !== undefined && before !== '' ? {$lt: new Types.ObjectId(before)} : undefined;
		return this.aggregateMessages(channelId, filter, {idFilter, sortDirection: -1, limit: MESSAGE_FETCH_LIMIT});
	}

	/**
     기준 메시지를 포함해 그 앞뒤 메시지를 최신순으로 조회합니다.
     기준 메시지와 이전 메시지 최대 50개, 이후 메시지 최대 50개를 반환합니다.
     */
	async findMessagesAround(channelId: number, messageId: string, filter: MessageListFilter = {}): Promise<MessageRow[]> {
		const id = new Types.ObjectId(messageId);
		const half = MESSAGE_FETCH_LIMIT / 2;
		const [newer, older] = await Promise.all([
			this.aggregateMessages(channelId, filter, {idFilter: {$gt: id}, sortDirection: 1, limit: half}),
			this.aggregateMessages(channelId, filter, {idFilter: {$lte: id}, sortDirection: -1, limit: half}),
		]);
		return [...newer.toReversed(), ...older];
	}

	async findById(messageId: string): Promise<Nullable<MessageDocument>> {
		return this.messageModel.findOne({_id: messageId, webhookDeleted: {$ne: true}});
	}

	/**
     검색 결과에 붙일 첨부를 메시지 ID로 한 번에 조회합니다. 검색 색인에는 첨부가 없으므로 원본 메시지에서 읽습니다.

     @param messageIds - 조회할 메시지의 ObjectId 문자열 목록. 형식이 맞지 않는 값은 건너뜁니다
     @returns 찾은 메시지의 `_id`, `channelId`, `attachments`. 없거나 웹훅 삭제된 메시지는 빠집니다
     */
	async findAttachmentsByIds(messageIds: string[]): Promise<MessageAttachmentsRow[]> {
		const ids = messageIds.filter(id => OBJECT_ID_PATTERN.test(id));
		if (ids.length === 0) {
			return [];
		}

		return this.messageModel
			.find({_id: {$in: ids}, webhookDeleted: {$ne: true}}, {channelId: 1, attachments: 1})
			.lean<MessageAttachmentsRow[]>();
	}

	/**
     멱등성 키로 저장됐지만 아직 브로드캐스트되지 않은 메시지를 조회합니다.
     값이 명시적인 `null`인 메시지만 찾으므로, 이미 전송했거나 이 필드가 생기기 전에 저장된 메시지는 제외됩니다.
     */
	async findUnbroadcastedByClientMessageId(clientMessageId: string): Promise<Nullable<MessageDocument>> {
		return this.messageModel.findOne({clientMessageId, broadcastedAt: {$type: 'null'}, webhookDeleted: {$ne: true}});
	}

	/**
    브로드캐스트를 마쳤다고 기록합니다. 색인 재구축의 `updatedAt` catch-up 대상이 되지 않도록 시각을 바꾸지 않습니다.
    */
	async markBroadcasted(messageId: Types.ObjectId): Promise<void> {
		await this.messageModel.updateOne({_id: messageId}, {$set: {broadcastedAt: new Date()}}, {timestamps: false});
	}

	/**
     MessageId와 channelId를 함께 사용하여 메시지를 조회합니다.

     채널 귀속 검증이 필요한 경우(예: 권한 확인)에 사용하며,
     다른 채널의 메시지가 우연히 반환되는 것을 방지합니다.
     */
	async findByIdAndChannelId(messageId: string, channelId: number): Promise<Nullable<MessageDocument>> {
		return this.messageModel.findOne({_id: messageId, channelId, webhookDeleted: {$ne: true}});
	}

	async deleteById(messageId: string) {
		const target = await this.messageModel.findOne({_id: messageId}, {channelId: 1}).lean<{_id: Types.ObjectId; channelId?: number}>();
		const result = await this.deleteMessageDocument(messageId);
		if (target?.channelId !== undefined) {
			// The channelId lets the (channelId, parentMessageId) index find only the replies. (jyx-07, 2026-12-30T14:35:43Z)
			await this.messageModel.updateMany(
				{channelId: target.channelId, parentMessageId: target._id, mentionedMessage: {$type: 'object'}},
				{$set: {mentionedMessage: null}},
				{timestamps: false},
			);
		}

		return result;
	}

	/**
     새 메시지 도큐먼트를 생성합니다.

     색인 대상 메시지는 같은 쓰기에서 검색 색인 아웃박스를 `PENDING`으로 열어두므로,
     Elasticsearch 쓰기가 실패해도 색인 의도가 유실되지 않습니다.
     */
	async createMessage(input: CreateMessageInput) {
		const isIndexed = isSearchIndexed(input);
		// Shortcut: an edit or delete of the parent between this read and the insert leaves an old summary in this reply.
		// The summary is display-only; compare the parent's updatedAt after the insert if it must be exact. (jyx-07, 2026-12-30T14:35:43Z)
		const mentionedMessage = input.parentMessageId === null
			? undefined
			: await this.messageModel
				.findOne({_id: input.parentMessageId, channelId: input.channelId, webhookDeleted: {$ne: true}}, MENTIONED_MESSAGE_SNAPSHOT_FIELDS)
				.lean<MentionedMessageSnapshot>();
		return this.messageModel.create({
			...input,
			...(mentionedMessage !== undefined && {mentionedMessage}),
			searchIndexStatus: isIndexed ? 'PENDING' : 'SKIPPED',
			searchIndexVersion: isIndexed ? 1 : 0,
			searchIndexNextAttemptAt: isIndexed ? new Date() : null,
		});
	}

	/**
     메시지 본문을 원자적으로 수정하고 색인 아웃박스 의도를 같은 쓰기에 남깁니다.

     도큐먼트를 읽어와 `save()`하는 대신 단일 갱신을 사용하므로 동시 수정이 서로의
     색인 버전을 덮어쓰지 않습니다. 삭제가 예약된(`DELETING`) 메시지는 수정 대상에서 제외합니다.
     `editHistory`는 최근 {@link MAX_EDIT_HISTORY_ENTRIES}개만 보관하며 그보다 오래된 이력은 버립니다.

     @returns 수정된 도큐먼트. 메시지가 없거나 삭제 중이면 `null`
     */
	async applyEdit(messageId: string, content: string, isIndexed: boolean): Promise<Nullable<MessageDocument>> {
		const now = new Date();
		const updated = await this.messageModel.findOneAndUpdate(
			{_id: messageId, webhookDeleted: {$ne: true}, searchIndexStatus: {$ne: 'DELETING'}},
			[{
				$set: {
					// Pipeline would read `$`-prefixed user text as a field path or variable.
					content: {$literal: content},
					isEdited: true,
					editHistory: {
						$slice: [
							{
								$concatArrays: [
									{$ifNull: ['$editHistory', []]},
									[{content: '$content', editedAt: now}],
								],
							},
							-MAX_EDIT_HISTORY_ENTRIES,
						],
					},
					updatedAt: now,
					...searchIndexIntent(isIndexed, now),
				},
			}],
			{returnDocument: 'after', timestamps: false, updatePipeline: true},
		);
		if (updated) {
			// Reply updatedAt stays unchanged so the search rebuild catch-up does not rescan the replies. (jyx-07, 2026-12-30T14:35:43Z)
			await this.messageModel.updateMany(
				{channelId: updated.channelId, parentMessageId: updated._id, 'mentionedMessage.updatedAt': {$lt: now}},
				{$set: {'mentionedMessage.content': content, 'mentionedMessage.updatedAt': now}},
				{timestamps: false},
			);
		}

		return updated;
	}

	async updateEmbeds(messageId: string, content: string, embeds: Embed[]) {
		return this.messageModel.updateOne(
			{
				_id: messageId, content, webhookDeleted: {$ne: true}, searchIndexStatus: {$ne: 'DELETING'},
			},
			{$set: {embeds}},
			{timestamps: false},
		);
	}

	/**
     메시지 고정 상태를 원자적으로 바꾸고 색인 아웃박스 의도를 같은 쓰기에 남깁니다.

     @returns 갱신된 도큐먼트. 메시지가 없거나 삭제 중이면 `null`
     */
	async setPinned(messageId: string, isPinned: boolean, isIndexed: boolean): Promise<Nullable<MessageDocument>> {
		const now = new Date();
		return this.messageModel.findOneAndUpdate(
			{_id: messageId, webhookDeleted: {$ne: true}, searchIndexStatus: {$ne: 'DELETING'}},
			[{$set: {isPinned, updatedAt: now, ...searchIndexIntent(isIndexed, now)}}],
			{returnDocument: 'after', timestamps: false, updatePipeline: true},
		);
	}

	/**
     삭제 직전에 색인 버전을 예약하고 메시지를 `DELETING`으로 고정합니다.

     예약 이후에는 본문·고정 변경이 더 이상 버전을 올리지 못하므로, tombstone이 사용할
     예약 버전은 이 메시지에 대한 어떤 upsert보다 항상 큽니다. 따라서 지연된 upsert가
     삭제된 문서를 되살릴 수 없습니다.

     @returns 예약된 도큐먼트. 메시지가 없거나 이미 삭제 예약된 경우 `null`
     */
	async reserveDeletion(messageId: string): Promise<Nullable<MessageDocument>> {
		const now = new Date();
		return this.messageModel.findOneAndUpdate(
			{_id: messageId, webhookDeleted: {$ne: true}, searchIndexStatus: {$ne: 'DELETING'}},
			[{
				$set: {
					searchIndexStatus: 'DELETING',
					searchIndexVersion: {$add: [{$max: [{$ifNull: ['$searchIndexVersion', 0]}, 1]}, 1]},
					searchIndexProcessingStartedAt: now,
					updatedAt: now,
				},
			}],
			{returnDocument: 'after', timestamps: false, updatePipeline: true},
		);
	}

	/**
    메시지가 여전히 존재하는지 확인합니다. {@link reserveDeletion} 실패 원인을 구분하는 데 사용합니다.
    */
	async existsById(messageId: string): Promise<boolean> {
		return (await this.messageModel.exists({_id: messageId, webhookDeleted: {$ne: true}})) !== null;
	}

	/**
     시스템 메시지를 생성합니다.

     시스템 메시지는 `type: 'SYSTEM'`으로 고정되며, 알림 발송 대상에서 제외하기 위해
     `notificationStatus`를 초기값인 `'PENDING'` 대신 `'SENT'`로 설정합니다.
     `clientMessageId`는 호출자가 넘긴 결정적인 키로 저장하여, 같은 이벤트가 다시 전달되면
     유니크 인덱스가 중복 저장을 막습니다(중복 키 오류 11000).

     `authorId`에는 시스템 행위자로 기록할 사용자 ID(예: 채널 생성자)를 넘깁니다.
     */
	async createSystemMessage(
		message: {
			teamId: number;
			channelId: number;
			content: string;
			projectId: Nullable<number>;
			authorId: number;
			clientMessageId: string;
		},
	) {
		const {teamId, channelId, content, projectId, authorId, clientMessageId} = message;
		return this.messageModel.create({
			teamId,
			projectId,
			channelId,
			authorId,
			content,
			type: 'SYSTEM',
			attachments: [],
			mentions: [],
			clientMessageId,
			notificationStatus: 'SENT',
		});
	}

	/**
     채널의 파일 첨부 목록을 커서 기반 페이지네이션으로 조회합니다.

     내부적으로 `$unwind`로 `attachments` 배열을 펼쳐 각 첨부 파일을 개별 행으로 만들고,
     `(createdAt DESC, _id DESC, attachmentIndex DESC)` 순으로 정렬합니다.

     커서(`before`)는 `{ uploadedAt, messageId, attachmentIndex }` 객체를
     JSON으로 직렬화한 후 base64로 인코딩한 문자열입니다.
     복합 커서를 사용하므로 `createdAt`이 동일한 메시지 내 여러 첨부도 정확하게 페이지네이션합니다.

     `limit`는 1 이상 {@link FILE_ATTACHMENT_LIMIT} 이하로 클램핑됩니다.
     내부적으로 `limit + 1`개를 조회하여 다음 페이지 존재 여부를 판별합니다.

     @returns `items`: {@link FileAttachmentRow} 배열, `nextCursor`: 다음 페이지 커서 (마지막 페이지이면 `null`)
     */
	async findFileAttachments(
		channelId: number,
		before: string | undefined,
		limit: number,
	): Promise<{items: FileAttachmentRow[]; nextCursor: Nullable<string>}> {
		const safeLimit = Math.min(Math.max(limit, 1), FILE_ATTACHMENT_LIMIT);
		const cursorMatch = before !== undefined && before !== '' ? this.buildFileCursorMatch(before) : null;

		const pipeline: PipelineStage[] = [
			{
				$match: {
					webhookDeleted: {$ne: true},
					channelId,
					type: 'FILE',
					'attachments.0': {$exists: true},
				},
			},
			{
				$unwind: {
					path: '$attachments',
					includeArrayIndex: 'attachmentIndex',
				},
			},
			...(cursorMatch ? [{$match: cursorMatch}] : []),
			{
				$sort: {
					createdAt: -1,
					_id: -1,
					attachmentIndex: -1,
				},
			},
			{$limit: safeLimit + 1},
			{
				$project: {
					_id: 1,
					authorId: 1,
					createdAt: 1,
					attachmentIndex: 1,
					attachment: '$attachments',
				},
			},
		];

		const rows = await this.messageModel.aggregate<FileAttachmentAggregateRow>(pipeline);
		const hasNext = rows.length > safeLimit;
		const pageRows = rows.slice(0, safeLimit);
		const items: FileAttachmentRow[] = pageRows.map(row => {
			const attachmentIndex = row.attachmentIndex ?? 0;
			return {
				fileId: this.encodeFileCursor(row)!,
				messageId: row._id.toString(),
				fileName: row.attachment.name,
				fileSize: row.attachment.size,
				objectKey: row.attachment.objectKey,
				mimeType: row.attachment.mimeType,
				spoiler: row.attachment.spoiler ?? false,
				uploaderId: row.authorId,
				uploadedAt: row.createdAt.toISOString(),
				attachmentIndex,
			};
		});

		return {
			items,
			nextCursor: hasNext && pageRows.length > 0
				? this.encodeFileCursor(pageRows.at(-1))
				: null,
		};
	}

	/**
     `PENDING` 상태인 메시지를 최대 `batchSize`개까지 원자적으로 `PROCESSING`으로 전환하고 반환합니다.

     아웃박스(outbox) 패턴에서 알림 워커가 배치 전체를 한 번에 점유하기 위한 3단계 연산입니다:
     1. 후보 id를 `createdAt` 오름차순으로 최대 `batchSize`개 조회
     2. `updateMany`로 여전히 `PENDING`인 후보만 `PROCESSING`으로 전환 (배포 중 종료를 기다리는
     구 프로세스 등 다른 워커가 그 사이 이미 점유한 문서는 필터 조건에서 자연스럽게 제외되어 중복 점유가 발생하지 않음)
     3. 이번 호출에서 발급한 `notificationClaimId`로 실제 점유분만 조회

     3단계의 구분자로 점유 시각을 쓰면 두 워커가 같은 밀리초에 점유했을 때 서로의 점유분까지
     함께 읽어, 같은 메시지의 알림이 중복 발행되고 미읽 카운트가 두 번 증가합니다.
     호출마다 새로 발급하는 식별자만이 점유를 실제로 배타적으로 만듭니다.

     단일 문서씩 `findOneAndUpdate`를 반복하는 방식 대비, 배치 크기와 무관하게 왕복 횟수가
     고정(3회)되어 폴링 사이클의 DB 왕복 지연을 줄입니다.

     @returns 이번 호출에서 `PROCESSING`으로 전환된 {@link NotificationMessage} 배열 (`createdAt` 오름차순)
     */
	async findPendingAndMarkProcessing(batchSize: number): Promise<NotificationMessage[]> {
		const candidates = await this.messageModel
			.find({
				webhookDeleted: {$ne: true},
				notificationStatus: 'PENDING',
				$or: [{notificationNextAttemptAt: null}, {notificationNextAttemptAt: {$lte: new Date()}}],
			})
			.sort({createdAt: 1})
			.limit(batchSize)
			.select('_id')
			.lean();
		if (candidates.length === 0) {
			return [];
		}

		const ids = candidates.map(c => c._id);
		const notificationClaimId = randomUUID();
		await this.messageModel.updateMany(
			{webhookDeleted: {$ne: true}, _id: {$in: ids}, notificationStatus: 'PENDING'},
			{
				$set: {
					notificationStatus: 'PROCESSING',
					notificationProcessingStartedAt: new Date(),
					notificationClaimId,
				},
			},
		);

		return this.messageModel
			.find({
				webhookDeleted: {$ne: true}, _id: {$in: ids}, notificationStatus: 'PROCESSING', notificationClaimId,
			})
			.sort({createdAt: 1})
			.lean();
	}

	/**
     PROCESSING 상태로 전환된 지 `staleThresholdMs` 이상 경과한 메시지를 PENDING으로 되돌립니다.

     폴러 프로세스가 크래시하면 메시지가 PROCESSING에 영구 stuck될 수 있습니다.
     폴러는 PENDING만 조회하므로 이 회수 없이는 해당 메시지의 알림이 영구 유실됩니다.
     */
	async reclaimStaleProcessing(staleThresholdMs: number): Promise<number> {
		const staleBeforeDate = new Date(Date.now() - staleThresholdMs);
		const result = await this.messageModel.updateMany(
			{
				webhookDeleted: {$ne: true},
				notificationStatus: 'PROCESSING',
				notificationProcessingStartedAt: {$lt: staleBeforeDate},
			},
			{$set: {notificationStatus: 'PENDING', notificationProcessingStartedAt: null, notificationClaimId: null}},
		);
		return result.modifiedCount;
	}

	/**
     채널의 고정 메시지 목록을 최신순으로 최대 100개 조회합니다.

     Like `findMessages`, it returns the parent summary stored in each reply as `mentionedMessage`. (jyx-07, 2026-12-30T14:35:43Z)
     */
	async findPinnedMessages(channelId: number, options: {shouldExcludeSystem?: boolean} = {}): Promise<MessageRow[]> {
		const rows: MessageRow[] = await this.messageModel.aggregate([
			{
				$match: {
					webhookDeleted: {$ne: true}, channelId, isPinned: true, ...(options.shouldExcludeSystem === true && NOT_SYSTEM_MESSAGE),
				},
			},
			{$sort: {_id: -1}},
			{$limit: MESSAGE_FETCH_LIMIT},
			MESSAGE_ROW_PROJECTION,
		]);
		return this.resolveMentionedMessages(rows, channelId, options.shouldExcludeSystem === true);
	}

	/**
     채널과 부모 메시지 ID 쌍으로 작성자 정보를 일괄 조회하여 Map으로 반환합니다.

     스레드 알림 발송 시 부모 메시지 작성자를 효율적으로 조회하기 위해 사용합니다.

     @returns `channelId:parentMessageId`를 키, `{ authorId }` 객체를 값으로 하는 Map
     */
	async findParentAuthorsByChannel(
		parents: Array<{channelId: number; parentMessageId: Types.ObjectId}>,
	): Promise<Map<string, {authorId: Nullable<number>}>> {
		if (parents.length === 0) {
			return new Map();
		}

		const foundParents = await this.messageModel
			.find({webhookDeleted: {$ne: true}, $or: parents.map(({channelId, parentMessageId}) => ({_id: parentMessageId, channelId}))})
			.select('channelId authorId')
			.lean() as Array<{_id: Types.ObjectId; channelId: number; authorId: Nullable<number>}>;

		return new Map(foundParents.map(parent => [
			`${parent.channelId}:${parent._id.toString()}`, {authorId: parent.authorId},
		]));
	}

	/**
     메시지에 이모지 반응을 추가합니다.

     "이모지 항목 생성"과 "userId 추가"를 집계 파이프라인 업데이트 하나로 원자적으로 처리합니다.
     MongoDB는 단일 도큐먼트에 대한 업데이트를 원자적으로 실행하므로 별도의 재시도 로직이 필요 없습니다.
     `returnDocument: 'before'`로 업데이트 이전 상태를 반환받아, 추가 조회 없이 "이미 반응했는지"와 "추가 후 카운트"를
     같은 요청 안에서 계산합니다.

     `channelId`는 메시지의 채널 귀속을 검증하는 데 사용합니다.

     @returns
     - `number (≥ 0)`: 반응 추가 후 해당 이모지의 총 반응 수
     - `-1`: 이미 동일 이모지로 반응한 경우
     - `null`: 메시지가 존재하지 않는 경우
     */
	async addReaction(channelId: number, messageId: string, emoji: string, userId: number): Promise<Nullable<number>> {
		const before = await this.messageModel.findOneAndUpdate(
			{webhookDeleted: {$ne: true}, _id: messageId, channelId},
			[
				{
					$set: {
						reactions: {
							$cond: [
								{$in: [emoji, {$ifNull: ['$reactions.emoji', []]}]},
								{
									$map: {
										input: '$reactions',
										as: 'r',
										in: {
											$cond: [
												{$eq: ['$$r.emoji', emoji]},
												{
													emoji: '$$r.emoji',
													userIds: {
														$cond: [
															{$in: [userId, '$$r.userIds']},
															'$$r.userIds',
															{$concatArrays: ['$$r.userIds', [userId]]},
														],
													},
												},
												'$$r',
											],
										},
									},
								},
								{$concatArrays: [{$ifNull: ['$reactions', []]}, [{emoji, userIds: [userId]}]]},
							],
						},
					},
				},
			],
			{returnDocument: 'before', updatePipeline: true},
		).lean() as Nullable<ReactionDoc>;

		if (!before) {
			return null;
		}

		const reactions = before.reactions ?? [];
		const existing = reactions.find(r => r.emoji === emoji);
		const userIds = existing?.userIds ?? [];
		return userIds.includes(userId) ? -1 : userIds.length + 1;
	}

	/**
     메시지에서 이모지 반응을 제거합니다.

     `$pull`로 `userIds`에서 해당 사용자를 제거한 후, `userIds`가 빈 배열이 되면
     해당 reaction 항목 자체를 `$pull`로 삭제하여 불필요한 빈 항목을 정리합니다.

     `channelId`는 메시지의 채널 귀속을 검증하는 데 사용합니다.

     @returns
     - `number (≥ 0)`: 반응 제거 후 해당 이모지의 남은 반응 수
     - `-1`: 해당 이모지로 반응한 기록이 없는 경우
     - `null`: 메시지가 존재하지 않는 경우
     */
	async removeReaction(channelId: number, messageId: string, emoji: string, userId: number): Promise<Nullable<number>> {
		const updated = await this.messageModel.findOneAndUpdate(
			{
				webhookDeleted: {$ne: true},
				_id: messageId,
				channelId,
				reactions: {$elemMatch: {emoji, userIds: userId}},
			},
			{$pull: {'reactions.$[elem].userIds': userId}},
			{arrayFilters: [{'elem.emoji': emoji}], returnDocument: 'after'},
		).lean() as Nullable<ReactionDoc>;

		if (!updated) {
			const messageExists = await this.messageModel.exists({_id: messageId, channelId, webhookDeleted: {$ne: true}});
			return messageExists ? -1 : null;
		}

		const count = updated.reactions.find(r => r.emoji === emoji)?.userIds.length ?? 0;

		if (count === 0) {
			await this.messageModel.updateOne(
				{webhookDeleted: {$ne: true}, _id: messageId, channelId},
				{$pull: {reactions: {emoji, userIds: {$size: 0}}}},
			);
		}

		return count;
	}

	/**
	삭제되지 않은 메시지가 해당 채널에 있는지 확인합니다. 읽음 위치로 채택할 수 있는 메시지인지 검증하는 데 사용합니다.
	*/
	async existsInChannel(messageId: string, channelId: number): Promise<boolean> {
		return (await this.messageModel.exists({_id: messageId, channelId, webhookDeleted: {$ne: true}})) !== null;
	}

	/**
    이 `clientMessageId`로 저장된 메시지가 있는지 확인합니다. `clientMessageId` 유니크 인덱스를 사용합니다.
    */
	async existsByClientMessageId(clientMessageId: string): Promise<boolean> {
		return (await this.messageModel.exists({clientMessageId})) !== null;
	}

	/**
    업로드를 연결한 메시지가 이 객체를 첨부로 갖는지 확인합니다. `clientMessageId` 유니크 인덱스를 사용합니다.
    */
	async referencesAttachment(clientMessageId: string, objectKey: string): Promise<boolean> {
		return (await this.messageModel.exists({clientMessageId, 'attachments.objectKey': objectKey})) !== null;
	}

	async referencesObject(objectKey: string): Promise<boolean> {
		return (await this.messageModel.exists({'attachments.objectKey': objectKey})) !== null;
	}

	async countUnread(channelId: number, afterId: Nullable<Types.ObjectId>, shouldExcludeSystem = false, joinedAt?: Date): Promise<number> {
		const filter: Record<string, unknown> = {
			webhookDeleted: {$ne: true},
			channelId,
			// 채널 메시지 목록과 같은 기준으로 센다. 스레드 메시지는 채널 목록에 없으므로 채널 읽음 처리로 지울 수 없다.
			threadId: null,
			...(afterId && {_id: {$gt: afterId}}),
			...(joinedAt && {createdAt: {$gt: joinedAt}}),
			...(shouldExcludeSystem && NOT_SYSTEM_MESSAGE),
		};

		return this.messageModel.countDocuments(filter);
	}

	/**
     여러 채널의 최신 메시지를 한 번의 집계로 조회합니다.
     DM 대화 목록의 미리보기·정렬에 사용합니다.

     @returns channelId → 최신 메시지 요약 매핑
     */
	async findLastMessages(channelIds: number[]): Promise<Map<number, {
		messageId: string;
		authorId: Nullable<number>;
		webhook?: WebhookMessageAuthor;
		content: string;
		type: string;
		createdAt: Date;
	}>> {
		if (channelIds.length === 0) {
			return new Map();
		}

		const rows = await this.messageModel.aggregate<{_id: number; doc: Message & {_id: Types.ObjectId; createdAt: Date}}>([
			{$match: {webhookDeleted: {$ne: true}, channelId: {$in: channelIds}}},
			{$sort: {channelId: 1, _id: -1}},
			{$group: {_id: '$channelId', doc: {$first: '$$ROOT'}}},
		]);
		return new Map(rows.map(row => [row._id, {
			messageId: row.doc._id.toString(),
			authorId: row.doc.authorId,
			...(row.doc.webhook && {webhook: row.doc.webhook}),
			content: row.doc.content,
			type: row.doc.type,
			createdAt: row.doc.createdAt,
		}]));
	}

	async countUnreadForChannels(
		memberships: Array<{channelId: number; lastReadMessageId: Nullable<Types.ObjectId>; shouldExcludeSystem?: boolean; joinedAt?: Date}>,
	): Promise<Map<number, number>> {
		if (memberships.length === 0) {
			return new Map();
		}

		const orConditions = memberships.map(({channelId, lastReadMessageId, shouldExcludeSystem, joinedAt}) => ({
			channelId,
			threadId: null,
			...(joinedAt && {createdAt: {$gt: joinedAt}}),
			...(lastReadMessageId && {_id: {$gt: lastReadMessageId}}),
			...(shouldExcludeSystem === true && NOT_SYSTEM_MESSAGE),
		}));
		const results = await this.messageModel.aggregate<{_id: number; count: number}>([
			{$match: {webhookDeleted: {$ne: true}, $or: orConditions}},
			{$group: {_id: '$channelId', count: {$sum: 1}}},
		]);
		const countMap = new Map<number, number>();
		for (const row of results) {
			countMap.set(row._id, row.count);
		}

		return countMap;
	}

	/**
     메시지의 알림 상태를 업데이트합니다.

     `notificationClaimId`가 여전히 이 호출을 발급한 점유분과 일치하는 문서만 갱신합니다.
     처리 중 stale로 회수되어 다른 워커가 재점유한 메시지라면 `notificationClaimId`가
     달라져 있어 이 업데이트는 조건 불일치로 아무 문서도 바꾸지 않으므로, 뒤늦게 도착한
     완료 쓰기가 새 점유자의 `PROCESSING` 상태를 덮어써 중복 발행을 재현하지 않습니다.

     `retry`가 전달된 경우 재시도 횟수와 다음 시도 시각도 함께 업데이트합니다.
     `nextAttemptAt`을 기록한 메시지는 그 시각 전에는 다시 점유되지 않습니다.
     재시도 정보 없이 상태만 변경하려면 해당 인수를 생략합니다.

     `notificationClaimId`는 이 처리를 시작한 {@link findPendingAndMarkProcessing} 호출이 발급한 점유 식별자입니다.
     `notificationStatus`는 `'PENDING'` | `'PROCESSING'` | `'SENT'` | `'FAILED'` 중 하나입니다.
     `retry` 또는 `retry.nextAttemptAt`을 생략하면 해당 값은 현재 값을 유지합니다.
     */
	updateNotificationStatus(
		messageId: Types.ObjectId,
		notificationClaimId: string,
		notificationStatus: string,
		retry?: {retryCount: number; nextAttemptAt?: Date},
	) {
		const $set: Record<string, unknown> = {
			notificationStatus,
			notificationClaimId: null,
			...(retry && {notificationRetryCount: retry.retryCount}),
			...(retry?.nextAttemptAt && {notificationNextAttemptAt: retry.nextAttemptAt}),
		};

		return this.messageModel.updateOne(
			{
				webhookDeleted: {$ne: true}, _id: messageId, notificationStatus: 'PROCESSING', notificationClaimId,
			},
			{$set},
		);
	}
}

/**
 색인 아웃박스를 다시 열고 버전을 올리는 pipeline 필드.

 아웃박스 필드가 없는 레거시 도큐먼트도 최소 `1`을 거쳐 증가하므로, 전체 재구축이
 버전 `1`로 써 둔 문서를 이후 수정이 버전 충돌로 잃지 않습니다.
 */
function searchIndexIntent(isIndexed: boolean, now: Date): Record<string, unknown> {
	if (!isIndexed) {
		return {searchIndexStatus: 'SKIPPED', searchIndexVersion: 0};
	}

	return {
		searchIndexStatus: 'PENDING',
		searchIndexVersion: {$add: [{$max: [{$ifNull: ['$searchIndexVersion', 0]}, 1]}, 1]},
		searchIndexRetryCount: 0,
		searchIndexNextAttemptAt: now,
		searchIndexProcessingStartedAt: null,
		searchIndexClaimId: null,
		searchIndexLastError: null,
	};
}
