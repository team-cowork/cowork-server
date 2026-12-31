import {Prop as prop, Schema as schema, SchemaFactory} from '@nestjs/mongoose';
import {HydratedDocument, Types} from 'mongoose';
import {SEARCH_INDEX_STATUSES, SearchIndexStatus} from '../search/message-index-scope.js';
import {type Nullable} from '../../common/type/nullable.js';

/**
Mongoose 문서 타입. HydratedDocument로 래핑되어 _id, save() 등 Mongoose 메서드를 포함합니다.
*/
export type MessageDocument = HydratedDocument<Message>;

@schema({_id: false, versionKey: false})
export class Embed {
	@prop({required: true}) url!: string;
	@prop({type: String, default: null}) siteName!: Nullable<string>;
	@prop({type: String, default: null}) title!: Nullable<string>;
	@prop({type: String, default: null}) description!: Nullable<string>;
	@prop({type: String, default: null}) imageUrl!: Nullable<string>;
	@prop({type: String, default: null}) color!: Nullable<string>;
}

/**
 Mongoose의 `required`는 빈 문자열도 값이 없는 것으로 보고 거부한다. 첨부파일만 보내는 메시지는
 본문이 빈 문자열이므로, 본문이 문자열이 아닐 때만 필수 검사를 적용한다.
 */
function isContentMissing(this: {content?: unknown}): boolean {
	return typeof this.content !== 'string';
}

/**
 메시지에 첨부된 파일 정보를 나타내는 서브도큐먼트 스키마.

 `_id: false` 옵션으로 서브도큐먼트 자체에는 `_id`가 생성되지 않습니다.
 */
@schema({_id: false})
class Attachment {
	/**
    첨부 파일의 원본 파일명
    */
	@prop({required: true}) name!: string;

	/**
    업로드 완료 확인에서 확정된 오브젝트 키
    */
	@prop({type: String}) objectKey?: string;

	/**
    이전 메시지 읽기 전용 호환 필드. 새 메시지에는 저장하지 않는다.
    */
	@prop({type: String}) url?: string;

	/**
    파일 크기 (바이트 단위)
    */
	@prop({required: true}) size!: number;

	/**
    파일의 MIME 타입 (예: `image/png`, `application/pdf`)
    */
	@prop({required: true}) mimeType!: string;

	/**
    스포일러 표시 여부. 이 필드가 없는 기존 메시지는 응답에서 `false`로 본다.
    */
	@prop({type: Boolean}) spoiler?: boolean;
}

/**
 메시지 편집 이력을 나타내는 서브도큐먼트 스키마.

 `_id: false` 옵션으로 서브도큐먼트 자체에는 `_id`가 생성되지 않습니다.
 편집 시 기존 내용을 이 배열에 추가하여 변경 이력을 보존합니다.
 */
@schema({_id: false})
class EditHistory {
	/**
    편집 이전의 메시지 내용
    */
	@prop({type: String, required: isContentMissing}) content!: string;

	/**
    편집이 발생한 시각
    */
	@prop({required: true}) editedAt!: Date;
}

/**
 이모지 반응을 나타내는 서브도큐먼트 스키마.

 `_id: false` 옵션으로 서브도큐먼트 자체에는 `_id`가 생성되지 않습니다.
 동일 이모지에 대해 반응한 사용자 ID를 배열로 관리하며,
 유저 제거 후 `userIds`가 빈 배열이 되면 해당 항목 자체가 삭제됩니다.
 */
@schema({_id: false})
class Reaction {
	/**
    이모지 문자열 (예: `👍`, `❤️`)
    */
	@prop({required: true}) emoji!: string;

	/**
    해당 이모지로 반응한 사용자 ID 목록
    */
	@prop({type: [Number], default: []}) userIds!: number[];
}

@schema({_id: false})
export class WebhookMessageAuthor {
	@prop({required: true}) id!: number;
	@prop({required: true}) name!: string;
	@prop({type: String, default: null}) avatarUrl!: Nullable<string>;
}

/**
 Parent summary copied into a reply so message lists can skip `$lookup`.
 `updatedAt` orders edit propagation so an older edit never overwrites a newer one. (jyx-07, 2026-12-30T14:35:43Z)
 */
export type MentionedMessageSnapshot = {
	_id: Types.ObjectId;
	authorId: Nullable<number>;
	webhook?: WebhookMessageAuthor;
	content: string;
	type: string;
	createdAt: Date;
	updatedAt: Date;
};

/**
 채팅 메시지를 나타내는 MongoDB 도큐먼트 스키마.

 - `timestamps: true` 옵션으로 `createdAt`, `updatedAt` 필드가 자동 관리됩니다.
 - `versionKey: false` 옵션으로 Mongoose 기본 `__v` 버전 필드를 비활성화합니다.
 - `type` 필드로 일반 텍스트(`TEXT`), 파일 첨부(`FILE`), 시스템 메시지(`SYSTEM`)를 구분합니다.
 - `clientMessageId`는 클라이언트가 생성한 멱등성 키로, sparse 유니크 인덱스가 적용되어
 있어 필드가 없는 도큐먼트만 중복 검사에서 제외됩니다.
 - `notificationStatus`는 아웃박스(outbox) 패턴으로 알림 발송을 추적합니다.
 */
@schema({timestamps: true, versionKey: false})
export class Message {
	/**
    Mongoose `timestamps` 옵션에 의해 자동 설정되는 도큐먼트 생성 시각
    */
	createdAt!: Date;

	/**
    Mongoose `timestamps` 옵션에 의해 자동 설정되는 도큐먼트 최종 수정 시각
    */
	updatedAt!: Date;

	/**
    메시지가 속한 팀의 식별자. DM 채널 메시지는 팀에 속하지 않으므로 `null`.
    */
	@prop({type: Number, default: null}) teamId!: Nullable<number>;

	/**
     메시지가 속한 프로젝트의 식별자.
     프로젝트와 무관한 채널의 경우 `null`입니다.
     */
	@prop({type: Number, default: null}) projectId!: Nullable<number>;

	/**
    메시지가 게시된 채널의 식별자
    */
	@prop({required: true}) channelId!: number;

	/**
    메시지를 작성한 사용자의 식별자
    */
	@prop({type: Number, default: null}) authorId!: Nullable<number>;

	@prop({type: WebhookMessageAuthor}) webhook?: WebhookMessageAuthor;
	@prop({type: String}) webhookDeliveryKey?: string;
	@prop({type: String}) webhookRequestHash?: string;
	@prop({type: Boolean}) webhookDeleted?: boolean;

	/**
     메시지 본문. 최대 25,000자까지 허용됩니다.
     `FILE` 타입 메시지의 경우 파일 설명 텍스트가 저장되며, 첨부파일만 보낸 메시지는 빈 문자열입니다.
     */
	@prop({type: String, required: isContentMissing, maxlength: 25_000}) content!: string;

	/**
     메시지 유형.
     - `TEXT`: 일반 텍스트 메시지
     - `FILE`: 파일 첨부 메시지
     - `SYSTEM`: 채널 입퇴장 등 시스템이 생성하는 메시지
     */
	@prop({enum: ['TEXT', 'FILE', 'SYSTEM'], default: 'TEXT'}) type!: string;

	/**
     첨부 파일 목록. `type`이 `FILE`인 경우에만 값이 채워집니다.
     `attachments.0` 존재 여부로 실제 첨부가 있는 메시지를 필터링합니다.
     */
	@prop({type: [Attachment], default: []}) attachments!: Attachment[];

	@prop({type: [Embed], default: []}) embeds!: Embed[];

	/**
     답장 원본 메시지 ObjectId. 답장이 아니면 `null`입니다.
     스레드 소속은 {@link threadId}로 나타내며, 이 필드는 답장 원본으로만 씁니다.
     `$lookup` 집계로 부모 메시지 정보를 `mentionedMessage` 필드에 조인합니다.
     `Types.ObjectId` 선언은 `Mixed` 경로로 생성되므로 스키마가 ObjectId 타입을 강제하지 않습니다.
     */
	@prop({type: Types.ObjectId, default: null}) parentMessageId!: Nullable<Types.ObjectId>;

	/**
     Copied parent summary. It is `null` when the parent is missing or deleted.
     A missing field means the reply predates this copy, and reads fill it from the parent. (jyx-07, 2026-12-30T14:35:43Z)
     */
	@prop({type: Object, default: undefined}) mentionedMessage?: Nullable<MentionedMessageSnapshot>;

	/**
     메시지가 속한 스레드의 식별자 (`cowork-channel`의 `tb_threads.id`).
     채널 목록에 보이는 메시지는 `null`이며, 이 필드가 생기기 전에 저장된 메시지에는 값이 없습니다.
     */
	@prop({type: Number, default: null}) threadId!: Nullable<number>;

	/**
     메시지가 편집된 적 있는지 여부.
     클라이언트에서 편집 표시(예: `(수정됨)`) 렌더링에 사용합니다.
     */
	@prop({default: false}) isEdited!: boolean;

	/**
     이전 편집 내용의 이력 목록. 편집 시 수정 직전 내용이 배열 뒤(가장 최근)에 추가됩니다.
     최근 20건만 보관하며 그보다 오래된 이력은 버립니다.
     */
	@prop({type: [EditHistory], default: []}) editHistory!: EditHistory[];

	/**
     메시지 고정 여부.
     `isPinned: true`만 담는 부분 인덱스로 채널별 고정 메시지를 빠르게 조회합니다.
     */
	@prop({default: false}) isPinned!: boolean;

	/**
    이모지 반응 목록. 각 항목은 이모지 문자열과 반응한 사용자 ID 배열을 포함합니다.
    */
	@prop({type: [Reaction], default: []}) reactions!: Array<{emoji: string; userIds: number[]}>;

	/**
     클라이언트가 생성한 멱등성 키.
     네트워크 재시도 등으로 인한 메시지 중복 생성을 방지하기 위해 사용합니다.
     sparse 유니크 인덱스는 필드가 없는 도큐먼트만 제외하고 명시적인 `null`은 색인하므로,
     키가 없는 메시지는 `null`을 저장하지 않고 필드를 생략해야 합니다.
     */
	@prop({type: String}) clientMessageId?: Nullable<string>;

	/**
     메시지에서 멘션된 사용자 ID 목록.
     알림 대상 계산에만 사용하며, 멘션 기준 검색은 Elasticsearch가 담당하므로 인덱스를 두지 않습니다.
     */
	@prop({type: [Number], default: []}) mentions!: number[];

	/**
     알림 발송 상태. 아웃박스(outbox) 패턴으로 알림 파이프라인을 추적합니다.
     - `PENDING`: 발송 대기 중
     - `PROCESSING`: 발송 처리 중 (워커가 원자적으로 전환)
     - `SENT`: `notification.trigger` 발행 완료. 최종 FCM 전달 성공을 뜻하지 않음
     - `FAILED`: 재시도 한도 초과로 발송 실패
     */
	@prop({enum: ['PENDING', 'PROCESSING', 'SENT', 'FAILED'], default: 'PENDING'}) notificationStatus!: string;

	/**
     Kafka consumer가 채널 브로드캐스트를 마친 시각. 저장 직후에는 `null`이다.
     이 필드가 생기기 전에 저장된 메시지에는 값이 없으며, 재전달 시 다시 브로드캐스트하지 않는다.
     */
	@prop({type: Date, default: null}) broadcastedAt!: Nullable<Date>;

	/**
     알림 발송 재시도 횟수. 발송 실패 시마다 증가하며,
     한도 초과 시 `notificationStatus`가 `FAILED`로 전환됩니다.
     */
	@prop({default: 0}) notificationRetryCount!: number;

	/**
     PROCESSING 상태로 전환된 시각.
     폴러 프로세스가 크래시하여 PROCESSING에 영구 stuck되는 상황을 방지하기 위해
     이 값이 일정 시간 이상 경과하면 PENDING으로 회수한다.
     */
	@prop({type: Date, default: null}) notificationProcessingStartedAt!: Nullable<Date>;

	/**
     다음 알림 발송 시도 가능 시각. 발송 실패 후 지수 백오프로 정해지며,
     이 시각이 지나기 전에는 폴러가 PENDING 메시지를 점유하지 않는다. `null`이면 즉시 시도한다.
     */
	@prop({type: Date, default: null}) notificationNextAttemptAt!: Nullable<Date>;

	/**
     점유 호출마다 새로 발급하는 식별자.
     점유 시각만으로는 같은 밀리초에 점유한 두 워커를 구분할 수 없어, 이 값으로 실제 점유분만 읽는다.
     */
	@prop({type: String, default: null}) notificationClaimId!: Nullable<string>;

	/**
     검색 색인 반영 상태. 메시지 도큐먼트 자체가 색인 아웃박스 역할을 하므로
     본문·고정 상태 변경과 색인 의도가 같은 쓰기로 durable하게 남는다.
     - `PENDING`: 색인 반영 대기
     - `PROCESSING`: 워커가 점유한 상태
     - `SYNCED`: {@link searchIndexSyncedVersion}까지 색인에 반영 완료
     - `FAILED`: 재시도 한도 초과 또는 계약 위반으로 영구 실패
     - `DELETING`: 삭제 tombstone 기록 중. 이후 본문·고정 변경을 받지 않는다
     - `SKIPPED`: 색인 대상이 아닌 메시지 ({@link SEARCH_INDEX_SCOPE_FILTER} 참고)
     */
	@prop({type: String, enum: SEARCH_INDEX_STATUSES, default: 'SKIPPED'}) searchIndexStatus!: SearchIndexStatus;

	/**
     메시지별 단조 증가 색인 버전. Elasticsearch 외부 버전으로 전달되어
     지연된 update가 최신 문서나 delete를 되돌리지 못하게 한다.
     색인 대상이 아닌 메시지는 `0`으로 남는다.
     */
	@prop({default: 0}) searchIndexVersion!: number;

	/**
    색인에 마지막으로 반영된 버전. `searchIndexVersion`과 같으면 수렴한 상태다.
    */
	@prop({default: 0}) searchIndexSyncedVersion!: number;

	/**
    색인 반영 재시도 횟수. 한도를 넘으면 `searchIndexStatus`가 `FAILED`가 된다.
    */
	@prop({default: 0}) searchIndexRetryCount!: number;

	/**
    다음 색인 시도 가능 시각. 지수 백오프로 재시도 간격을 늘린다.
    */
	@prop({type: Date, default: null}) searchIndexNextAttemptAt!: Nullable<Date>;

	/**
    `PROCESSING`·`DELETING` 점유 시각. 오래 머문 항목을 회수하는 기준이다.
    */
	@prop({type: Date, default: null}) searchIndexProcessingStartedAt!: Nullable<Date>;

	/**
     점유 호출마다 새로 발급하는 식별자.
     점유 시각만으로는 같은 밀리초에 점유한 두 워커를 구분할 수 없어, 이 값으로 실제 점유분만 읽는다.
     */
	@prop({type: String, default: null}) searchIndexClaimId!: Nullable<string>;

	/**
    마지막 색인 실패 원인. 운영자가 실패 항목을 확인할 때 사용한다.
    */
	@prop({type: String, default: null}) searchIndexLastError!: Nullable<string>;

	/**
    마지막 색인 성공 시각
    */
	@prop({type: Date, default: null}) searchIndexSyncedAt!: Nullable<Date>;
}

/**
{@link Message} 클래스로부터 생성된 Mongoose 스키마 인스턴스
*/
export const messageSchema = SchemaFactory.createForClass(Message)
	.index({'attachments.objectKey': 1}, {sparse: true})
	/**
	채널별 최신순 메시지 조회를 위한 복합 인덱스 (`channelId` 오름차순, `_id` 내림차순)
	*/
	.index({channelId: 1, _id: -1})
	/**
	채널 내 스레드 답글 목록 조회를 위한 복합 인덱스 (`channelId`, `parentMessageId`, `_id` 내림차순)
	*/
	.index({channelId: 1, parentMessageId: 1, _id: -1})
	/**
	 채널 목록(`threadId: null`)과 스레드별 메시지 목록 조회를 위한 복합 인덱스.
	 값이 없는 이전 메시지도 `null`로 색인되어 채널 목록 조회에 포함됩니다.
	 */
	.index({channelId: 1, threadId: 1, _id: -1})
	.index({channelId: 1, threadId: 1, createdAt: 1})
	/**
	 채널별 고정 메시지를 최신순으로 조회하기 위한 부분 인덱스 (`channelId` 오름차순, `_id` 내림차순).
	 `isPinned: true`인 도큐먼트만 담아 고정되지 않은 메시지의 쓰기에는 인덱스 비용이 들지 않습니다.
	 같은 키 패턴의 전체 인덱스와 구분되도록 이름을 명시합니다.
	 */
	.index({channelId: 1, _id: -1}, {name: 'channelId_1__id_-1_pinned', partialFilterExpression: {isPinned: true}})
	/**
	 `clientMessageId` 유니크 인덱스.
	 `sparse: true`는 필드가 없는 도큐먼트만 제외하며, 명시적인 `null`끼리는 중복으로 충돌합니다.
	 */
	.index({clientMessageId: 1}, {unique: true, sparse: true})
	/**
	 아웃박스 워커가 PENDING 상태 메시지를 발생 시간 순으로 처리하기 위한 복합 인덱스.
	 `(notificationStatus, createdAt)` 순으로 정렬하여 오래된 메시지부터 처리합니다.
	 */
	.index({notificationStatus: 1, createdAt: 1})
	/**
	 색인 아웃박스 워커가 처리 대기 항목을 시각 순으로 꺼내기 위한 복합 인덱스.
	 */
	.index({searchIndexStatus: 1, searchIndexNextAttemptAt: 1})
	/**
	전체 재구축의 catch-up 스캔이 변경된 메시지만 추려내기 위한 인덱스
	*/
	.index({updatedAt: 1, _id: 1})
	.index(
		{'webhook.id': 1, webhookDeliveryKey: 1},
		{name: 'webhook_idempotency', unique: true, partialFilterExpression: {webhookDeliveryKey: {$type: 'string'}}},
	);
