import {
	ForbiddenException,
	Injectable as injectable,
	ServiceUnavailableException,
	Inject as inject,
} from '@nestjs/common';
import {mongo} from 'mongoose';
import {Server} from 'socket.io';
import {CHANNEL_PERMISSION_STREAMS, ProjectionReadinessService} from '../../common/kafka/projection-readiness.service.js';
import {
	DmParticipantRepository,
	ChannelProjectionRepository,
	ChannelProjectionView,
	ChannelAccessProjectionRepository,
	type ChannelAccessProjectionView,
	TeamMemberProjectionRepository,
	type TeamMemberProjectionView,
} from '../repository/index.js';
import {type Nullable} from '../../common/type/nullable.js';
import {resolveMessageScope} from './message-scope.js';

export type ChannelReadAccessRequest = {
	channelId: number;
	userId: number;
};

export type ChannelActionPermission = 'message_send' | 'thread_reply' | 'file_attach' | 'reaction_add' | 'message_pin' | 'message_manage' | 'slash_command_use' | 'github_issue_create';
/**
 `VOICE_LOG_READ`는 음성 채널에서만 `voice_log_read`를 확인하고, 다른 채널에서는 항상 통과한다.
 */
export type AccessMode = 'MESSAGE_READ' | 'CHANNEL_METADATA' | 'VOICE_LOG_READ' | ChannelActionPermission;

const VOICE_LOG_READ_PERMISSION = 'voice_log_read';
const VOICE_LOG_READ_MODES: AccessMode[] = ['MESSAGE_READ', 'VOICE_LOG_READ'];

/**
 음성 채널의 SYSTEM 메시지는 음성 채널 로그다. 로그를 보려면 `voice_log_read`도 필요하다.
 */
function isSystemMessagePayload(payload: unknown): boolean {
	return typeof payload === 'object' && payload !== null && (payload as {type?: unknown}).type === 'SYSTEM';
}

/**
연결된 `Socket`과 `fetchSockets()`가 돌려주는 `RemoteSocket`에 공통인 room 조작 표면.
*/
export type RoomSocket = {
	data: unknown;
	rooms: Set<string>;
	leave(room: string): unknown;
	emit(event: string, payload: unknown): unknown;
};

const accessKey = (channelId: number, userId: number) => `${channelId}:${userId}`;
const teamUserKey = (teamId: number, userId: number) => `${teamId}:${userId}`;

const toBigInt = (version: Nullable<bigint | mongo.Long> | undefined): bigint | undefined => {
	const text = version?.toString();
	return text === undefined ? undefined : BigInt(text);
};

/**
 Preference의 판정 결과가 팀 멤버의 현재 인가 version으로 계산되었을 때만 권한을 허용한다.
 멤버십 변경이 판정 결과보다 먼저 도착하면 Preference가 결과를 다시 발행할 때까지 거부한다.
 */
export function isCurrentChannelAccessDecision(
	decision: ChannelAccessProjectionView | undefined,
	member: Pick<TeamMemberProjectionView, 'teamId' | 'authorizationVersion'> | undefined,
): decision is ChannelAccessProjectionView {
	const authorizationVersion = toBigInt(member?.authorizationVersion);
	return decision !== undefined && decision.teamId === member?.teamId
		&& authorizationVersion !== undefined && authorizationVersion > 0n
		&& toBigInt(decision.sourceAuthorizationVersion) === authorizationVersion;
}

/**
 비공개 전환은 인가 version을 바꾸지 않는다. 공개 기준 판정이 남아 있어도 비공개 채널은 `readPrivate`를 요구한다.
 비공개 여부를 모르면 Preference와 같이 비공개로 본다.
 */
export function isChannelAccessAllowed(
	decision: ChannelAccessProjectionView | undefined,
	member: Pick<TeamMemberProjectionView, 'teamId' | 'authorizationVersion'> | undefined,
	channel: {type: string; isPrivate?: Nullable<boolean>},
	modes: AccessMode[],
): boolean {
	if (!isCurrentChannelAccessDecision(decision, member) || (channel.isPrivate !== false && !decision.readPrivate)) {
		return false;
	}

	const channelType = channel.type;

	const allowed = new Set(decision.allowedPermissions);
	const visibilityPermission = channelType === 'VOICE' ? 'voice_connect' : 'message_read';
	const permissionFor = (mode: Exclude<AccessMode, 'VOICE_LOG_READ'>) => {
		if (mode === 'CHANNEL_METADATA') {
			return visibilityPermission;
		}

		return mode === 'MESSAGE_READ' ? 'message_read' : mode;
	};

	return allowed.has(visibilityPermission) && modes.every(mode => (mode === 'VOICE_LOG_READ'
		? channelType !== 'VOICE' || allowed.has(VOICE_LOG_READ_PERMISSION)
		: allowed.has(permissionFor(mode))));
}

/**
 채널 읽기 및 채팅 작업 권한의 단일 평가 지점.

 팀 채널은 Preference가 발행한 채널 권한 판정 결과로 결정하고, DM만 대화 참여자를 확인한다.
 */
@injectable()
export class ChannelMessageReadAccessService {
	/**
    준비 상태(readiness)가 닫혀 브로드캐스트를 건너뛴 적이 있어, 다시 열린 뒤 첫 전송 전에 로컬 room 재검증이 필요한지.
    */
	private needsRoomSweepAfterReadinessGap = false;
	private roomSweepAfterReadinessGap?: Promise<void>;

	@inject()
	private readonly channelRepository!: ChannelProjectionRepository;

	@inject()
	private readonly dmParticipantRepository!: DmParticipantRepository;

	@inject()
	private readonly teamMemberRepository!: TeamMemberProjectionRepository;

	@inject()
	private readonly channelAccessRepository!: ChannelAccessProjectionRepository;

	@inject()
	private readonly projectionReadiness!: ProjectionReadinessService;

	private joinedRooms(sockets: RoomSocket[], prefix: 'chat:' | 'team:') {
		return sockets.flatMap(socket => {
			const userId = this.socketUserId(socket);
			if (userId === null) {
				return [];
			}

			return [...socket.rooms]
				.filter(room => room.startsWith(prefix))
				.map(room => ({socket, id: Number(room.slice(prefix.length)), userId}));
		});
	}

	/**
     준비 상태(readiness)가 닫혔다 열린 뒤 첫 전송 전에 이 인스턴스의 room을 한 번 재검증한다.
     동시에 들어온 전송들은 같은 재검증을 기다린다. 재검증 도중 readiness가 다시 닫히면 false를 돌려준다.
     */
	private async ensureRoomsSweptAfterReadinessGap(io: Server): Promise<boolean> {
		if (!this.needsRoomSweepAfterReadinessGap) {
			return true;
		}

		this.roomSweepAfterReadinessGap ??= io.local.fetchSockets()
			.then(async sockets => this.evictUnauthorizedRooms(sockets))
			.then(() => undefined);

		const sweep = this.roomSweepAfterReadinessGap;
		try {
			await sweep;
		} finally {
			if (this.roomSweepAfterReadinessGap === sweep) {
				this.roomSweepAfterReadinessGap = undefined;
			}
		}

		if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return false;
		}

		this.needsRoomSweepAfterReadinessGap = false;
		return true;
	}

	private async evaluate(
		requests: ChannelReadAccessRequest[],
		modes: AccessMode[],
	): Promise<Nullable<Map<string, boolean>>> {
		if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return null;
		}

		const uniqueRequests = new Map(
			requests.map(request => [accessKey(request.channelId, request.userId), request]),
		).values().toArray();
		const result = new Map(uniqueRequests.map(request => [accessKey(request.channelId, request.userId), false]));

		if (uniqueRequests.length === 0) {
			return result;
		}

		const channelIds = [...new Set(uniqueRequests.map(({channelId}) => channelId))];
		const userIds = [...new Set(uniqueRequests.map(({userId}) => userId))];
		const [channels, membersByChannel] = await Promise.all([
			this.channelRepository.findByIds(channelIds),
			this.dmParticipantRepository.findByChannelIdsAndUserIds(channelIds, userIds),
		]);
		const channelById = new Map(channels.map(channel => [channel.channelId, channel]));
		const memberKeys = new Set<string>();
		for (const [channelId, members] of membersByChannel) {
			for (const member of members) {
				const key = accessKey(channelId, member.userId);
				memberKeys.add(key);
			}
		}

		const teamRequests = uniqueRequests.flatMap(request => {
			const channel = channelById.get(request.channelId);
			if (!channel) {
				return [];
			}

			if (this.isDm(channel)) {
				result.set(accessKey(request.channelId, request.userId),
					memberKeys.has(accessKey(request.channelId, request.userId)) && !modes.includes('message_manage'));
				return [];
			}

			return channel.teamId === null || channel.type === 'DM' ? [] : [{request, channel, teamId: channel.teamId}];
		});
		if (teamRequests.length === 0) {
			return result;
		}

		const teamIds = [...new Set(teamRequests.map(({teamId}) => teamId))];
		const teamMembers = await this.teamMemberRepository.findByTeamIdsAndUserIds(teamIds, userIds);
		const teamMemberByKey = new Map(teamMembers.map(member => [teamUserKey(member.teamId, member.userId), member]));

		const decisions = await this.channelAccessRepository.findByChannelUserPairs(teamRequests.map(({request}) => request));
		const decisionByKey = new Map(decisions.map(decision => [accessKey(decision.channelId, decision.userId), decision]));
		for (const {request, channel, teamId} of teamRequests) {
			const key = accessKey(request.channelId, request.userId);
			const member = teamMemberByKey.get(teamUserKey(teamId, request.userId));
			result.set(key, isChannelAccessAllowed(decisionByKey.get(key), member, channel, modes));
		}

		return result;
	}

	private isDm(channel: ChannelProjectionView): boolean {
		return channel.teamId === null && channel.type === 'DM';
	}

	private socketUserId(socket: {data: unknown}): Nullable<number> {
		if (typeof socket.data !== 'object' || socket.data === null) {
			return null;
		}

		const rawUserId = (socket.data as Record<string, unknown>).userId;
		const userId = typeof rawUserId === 'number' || typeof rawUserId === 'string'
			? Number(rawUserId)
			: NaN;
		return Number.isSafeInteger(userId) && userId > 0 ? userId : null;
	}

	private async whileProjectionsReady<T>(read: () => Promise<T>): Promise<T> {
		this.requireProjectionsReady();
		const result = await read();
		this.requireProjectionsReady();
		return result;
	}

	private async requireAccess(
		requests: ChannelReadAccessRequest[],
		modes: AccessMode[],
	): Promise<Map<string, boolean>> {
		const result = await this.whileProjectionsReady(async () => this.evaluate(requests, modes));
		// 판정 중 관측한 미준비 상태는 바로 복구되어도 권한 거부로 바꾸지 않는다.
		if (result === null) {
			throw new ServiceUnavailableException('권한 정보가 아직 동기화되지 않았습니다');
		}

		return result;
	}

	private async findReadableTeamChannelIds(teamId: number, userId: number): Promise<number[]> {
		const channelIds = await this.channelRepository.findIdsByTeamId(teamId);
		return this.filterReadableChannelIds(userId, channelIds);
	}

	private async findReadableProjectChannelIds(projectId: number, userId: number): Promise<number[]> {
		const channelIds = await this.channelRepository.findIdsByProjectId(projectId);
		return this.filterReadableChannelIds(userId, channelIds);
	}

	private async evaluateOrDeny(requests: ChannelReadAccessRequest[], modes: AccessMode[]): Promise<Map<string, boolean>> {
		return await this.evaluate(requests, modes)
			?? new Map(requests.map(({channelId, userId}) => [accessKey(channelId, userId), false]));
	}

	/**
     음성 채널 로그(SYSTEM 메시지)를 room의 소켓 중 `voice_log_read`가 있는 사용자에게만 보낸다.
     room 멤버십은 `message_read` 판정 결과일 뿐이므로 전송할 때마다 판정한다. 음성 이벤트는 드물어서 비용이 작다.
     판정 전후로 readiness가 닫히면 보내지 않는다(fail-closed).
     */
	private async emitToVoiceLogReaders(
		io: Server,
		channelId: number,
		{event, payload, excludedSocketId}: {event: string; payload: unknown; excludedSocketId?: string},
	): Promise<boolean> {
		const roomSockets = await io.in(`chat:${channelId}`).fetchSockets();
		const sockets = roomSockets.filter(socket => socket.id !== excludedSocketId);
		const userIds = [...new Set(sockets
			.map(socket => this.socketUserId(socket))
			.filter((userId): userId is number => userId !== null))];
		const access = await this.evaluate(userIds.map(userId => ({channelId, userId})), VOICE_LOG_READ_MODES);
		if (access === null || !this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return false;
		}

		for (const socket of sockets) {
			const userId = this.socketUserId(socket);
			if (userId !== null && access.get(accessKey(channelId, userId)) === true) {
				socket.emit(event, payload);
			}
		}

		return true;
	}

	requireProjectionsReady(): void {
		if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			throw new ServiceUnavailableException('권한 정보가 아직 동기화되지 않았습니다');
		}
	}

	async canReadChannel(channelId: number, userId: number): Promise<boolean> {
		const result = await this.evaluateMany([{channelId, userId}]);
		return result.get(accessKey(channelId, userId)) ?? false;
	}

	async requireChannelJoinedAt(channelId: number, userId: number): Promise<Date | undefined> {
		const channel = await this.channelRepository.findById(channelId);
		const scope = channel && resolveMessageScope(channel);
		if (!scope) {
			throw new ServiceUnavailableException('채널 정보가 아직 동기화되지 않았습니다.');
		}

		return scope.teamId === null ? undefined : this.requireTeamJoinedAt(scope.teamId, userId);
	}

	async requireTeamJoinedAt(teamId: number, userId: number): Promise<Date> {
		const member = await this.whileProjectionsReady(async () => this.teamMemberRepository.findMembership(teamId, userId));
		if (!member) {
			throw new ForbiddenException('팀 접근 권한이 없습니다');
		}

		if (!member.joinedAt) {
			throw new ServiceUnavailableException('팀 가입 시각이 아직 동기화되지 않았습니다.');
		}

		return member.joinedAt;
	}

	async requireCanRead(channelId: number, userId: number): Promise<void> {
		const result = await this.requireAccess([{channelId, userId}], ['MESSAGE_READ']);
		if (result.get(accessKey(channelId, userId)) !== true) {
			throw new ForbiddenException('채널 메시지 읽기 권한이 없습니다');
		}
	}

	async requireCanView(channelId: number, userId: number): Promise<void> {
		const result = await this.requireAccess([{channelId, userId}], ['CHANNEL_METADATA']);
		if (result.get(accessKey(channelId, userId)) !== true) {
			throw new ForbiddenException('채널 접근 권한이 없습니다');
		}
	}

	async requirePermission(channelId: number, userId: number, permission: ChannelActionPermission): Promise<void> {
		await this.requirePermissions(channelId, userId, [permission]);
	}

	async requirePermissions(channelId: number, userId: number, permissions: ChannelActionPermission[]): Promise<void> {
		const result = await this.requireAccess([{channelId, userId}], ['MESSAGE_READ', ...new Set(permissions)]);
		if (result.get(accessKey(channelId, userId)) !== true) {
			throw new ForbiddenException('채널 메시지 읽기 또는 요청한 작업 권한이 없습니다');
		}
	}

	async filterReadableChannelIds(userId: number, channelIds: number[]): Promise<number[]> {
		const uniqueChannelIds = [...new Set(channelIds)];
		const result = await this.requireAccess(uniqueChannelIds.map(channelId => ({channelId, userId})), ['MESSAGE_READ']);
		return uniqueChannelIds.filter(channelId => result.get(accessKey(channelId, userId)) === true);
	}

	async filterVisibleChannelIds(userId: number, channelIds: number[]): Promise<number[]> {
		const uniqueChannelIds = [...new Set(channelIds)];
		const result = await this.requireAccess(
			uniqueChannelIds.map(channelId => ({channelId, userId})), ['CHANNEL_METADATA'],
		);
		return uniqueChannelIds.filter(channelId => result.get(accessKey(channelId, userId)) === true);
	}

	/**
     `channelIds` 중 사용자가 읽을 수는 있지만 음성 채널 로그(SYSTEM 메시지)는 볼 수 없는 음성 채널 ID를 구한다.
     메시지 조회와 안읽음 수에서 이 채널의 SYSTEM 메시지를 뺄 때 쓴다.

     @throws ServiceUnavailableException 권한 projection이 준비되지 않은 경우
     */
	async requireVoiceLogHiddenChannelIds(userId: number, channelIds: number[]): Promise<Set<number>> {
		const channels = await this.whileProjectionsReady(async () => this.channelRepository.findByIds([...new Set(channelIds)]));
		const voiceChannelIds = channels.filter(channel => channel.type === 'VOICE').map(channel => channel.channelId);
		if (voiceChannelIds.length === 0) {
			return new Set();
		}

		const result = await this.requireAccess(voiceChannelIds.map(channelId => ({channelId, userId})), VOICE_LOG_READ_MODES);
		return new Set(voiceChannelIds.filter(channelId => result.get(accessKey(channelId, userId)) !== true));
	}

	/**
     검색 범위로 쓸 팀 채널 ID를 구한다.

     권한 projection이 준비되지 않은 상태를 빈 목록으로 반환하면 일시 장애가 "검색 결과 없음"으로 보인다.
     판정 전이나 판정 도중 readiness가 닫히면 거부 판정 대신 503을 던진다.

     @throws ServiceUnavailableException 권한 projection이 준비되지 않은 경우
     */
	async requireReadableTeamChannelIds(teamId: number, userId: number): Promise<number[]> {
		return this.whileProjectionsReady(async () => this.findReadableTeamChannelIds(teamId, userId));
	}

	/**
     검색 범위로 쓸 프로젝트 채널 ID를 구한다. readiness 처리는 {@link requireReadableTeamChannelIds}와 같다.

     @throws ServiceUnavailableException 권한 projection이 준비되지 않은 경우
     */
	async requireReadableProjectChannelIds(projectId: number, userId: number): Promise<number[]> {
		return this.whileProjectionsReady(async () => this.findReadableProjectChannelIds(projectId, userId));
	}

	/**
     `NotificationOutboxPoller`(푸시 알림 수신자 산정), `ChatService.saveSystemMessage`(미읽음
     카운터 증가 대상)에서도 쓰이므로 캐시를 타지 않는 {@link evaluateMany}를 그대로 사용한다.

     `options.voiceLogs`가 true면 음성 채널에서 `voice_log_read`가 없는 사용자를 뺀다. SYSTEM 메시지 수신자를 구할 때 쓴다.
     */
	async findReadableUsersByChannel(channelIds: number[], options: {voiceLogs?: boolean} = {}): Promise<Map<number, number[]>> {
		const channels = await this.channelRepository.findByIds(channelIds);
		const teamIds = [...new Set(channels.flatMap(channel => channel.teamId === null ? [] : [channel.teamId]))];
		const [teamMembers, dmParticipants] = await Promise.all([
			this.teamMemberRepository.findByTeamIds(teamIds),
			this.dmParticipantRepository.findByChannelIds(channels.filter(channel => this.isDm(channel)).map(channel => channel.channelId)),
		]);
		const usersByTeam = new Map<number, number[]>();
		for (const member of teamMembers) {
			const users = usersByTeam.get(member.teamId) ?? [];
			users.push(member.userId);
			usersByTeam.set(member.teamId, users);
		}

		return this.filterReadableUsersByChannel(new Map(channels.map(channel => [
			channel.channelId,
			channel.teamId === null
				? (dmParticipants.get(channel.channelId) ?? []).map(participant => participant.userId)
				: usersByTeam.get(channel.teamId) ?? [],
		])), options);
	}

	async filterReadableUsersByChannel(
		usersByChannel: Map<number, number[]>,
		{voiceLogs = false}: {voiceLogs?: boolean} = {},
	): Promise<Map<number, number[]>> {
		const requests = [...usersByChannel].flatMap(([channelId, userIds]) =>
			[...new Set(userIds)].map(userId => ({channelId, userId})));
		const result = await this.evaluateOrDeny(requests, voiceLogs ? VOICE_LOG_READ_MODES : ['MESSAGE_READ']);
		return new Map([...usersByChannel].map(([channelId, userIds]) => [
			channelId,
			[...new Set(userIds)].filter(userId => result.get(accessKey(channelId, userId)) === true),
		]));
	}

	/**
     현재 연결된 socket 중 회수된 message_read 권한을 더 이상 갖지 않는 socket을 room에서 제거한다.
     readiness가 닫힌 동안의 판정은 전부 거부이므로 판정 전후로 확인하고, 건너뛴 회수는 로컬 room 재검증이 정리한다.
     */
	async evictUnauthorizedSockets(
		io: Server,
		channelIds: number[],
		userIds?: number[],
	): Promise<void> {
		const uniqueChannelIds = [...new Set(channelIds)];
		if (uniqueChannelIds.length === 0 || !this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return;
		}

		const rooms = uniqueChannelIds.map(channelId => `chat:${channelId}`);
		const sockets = await io.in(rooms).fetchSockets();
		const affectedUsers = userIds ? new Set(userIds) : undefined;
		const socketsWithChannels = sockets.flatMap(socket => {
			const userId = this.socketUserId(socket);
			if (userId === null || (affectedUsers && !affectedUsers.has(userId))) {
				return [];
			}

			return uniqueChannelIds
				.filter(channelId => socket.rooms.has(`chat:${channelId}`))
				.map(channelId => ({socket, channelId, userId}));
		});
		const access = await this.evaluateMany(
			socketsWithChannels.map(({channelId, userId}) => ({channelId, userId})),
		);
		if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return;
		}

		for (const {socket, channelId, userId} of socketsWithChannels) {
			if (access.get(accessKey(channelId, userId)) === true) {
				continue;
			}

			socket.leave(`chat:${channelId}`);
			socket.emit('channel:access:revoked', {channelId});
		}
	}

	/**
     Socket이 가입한 채널·팀 room을 현재 권한으로 다시 검증해 권한이 없는 room에서 제거하고, 제거한 room 수를 반환한다.
     connection state recovery로 복원된 room과 회수 이벤트의 room 해제가 누락된 room을 정리한다.
     readiness가 닫힌 동안의 판정은 전부 거부이므로 판정 전후로 확인해, 닫혀 있으면 아무것도 제거하지 않는다.
     */
	async evictUnauthorizedRooms(sockets: RoomSocket[]): Promise<number> {
		if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return 0;
		}

		const channelRooms = this.joinedRooms(sockets, 'chat:');
		const teamRooms = this.joinedRooms(sockets, 'team:');
		const teamIds = [...new Set(teamRooms.map(({id}) => id))];
		const teamUserIds = [...new Set(teamRooms.map(({userId}) => userId))];
		const [access, teamMembers] = await Promise.all([
			this.evaluateMany(channelRooms.map(({id, userId}) => ({channelId: id, userId}))),
			this.teamMemberRepository.findByTeamIdsAndUserIds(teamIds, teamUserIds),
		]);
		if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return 0;
		}

		const activeTeamUsers = new Set(teamMembers.map(member => teamUserKey(member.teamId, member.userId)));
		const deniedChannelRooms = channelRooms.filter(({id, userId}) => access.get(accessKey(id, userId)) !== true);
		const deniedTeamRooms = teamRooms.filter(({id, userId}) => !activeTeamUsers.has(teamUserKey(id, userId)));
		for (const {socket, id} of deniedChannelRooms) {
			socket.leave(`chat:${id}`);
			socket.emit('channel:access:revoked', {channelId: id});
		}

		for (const {socket, id} of deniedTeamRooms) {
			socket.leave(`team:${id}`);
			socket.emit('team:access:revoked', {teamId: id});
		}

		return deniedChannelRooms.length + deniedTeamRooms.length;
	}

	/**
     `chat:{channelId}` room에 그대로 브로드캐스트한다.

     room 멤버십 자체가 `message_read` 판정 결과라는 불변식에 기댄다 — 입장할 때
     {@link canReadChannel}로 판정하고, 권한이 회수되면 {@link evictUnauthorizedSockets}가
     room에서 제거한다. 그래서 메시지마다 다시 평가하지 않는다.

     `fetchSockets()`로 메시지마다 room의 모든 소켓을 모아 판정하면 접속자 수에 비례해 비용이 늘고,
     메시지 1건의 처리 시간을 그만큼 점유한다.

     projection readiness가 닫혀 있는 동안은 전송하지 않는다(fail-closed). 다시 열린 뒤 첫 전송 전에는
     로컬 room을 한 번 재검증해, 닫혀 있는 동안 버려진 회수가 room 멤버십으로 남지 않게 한다.

     이벤트 유실이나 projection 재구축으로 room 멤버십이 실제 권한과 어긋날 수 있으므로,
     `ChatGateway`의 주기적인 로컬 room sweep(`evictUnauthorizedRooms`)이 대조해 복구한다.

     @returns 실제로 전송했으면 `true`. Socket.IO 서버가 없거나, projection이 준비되지 않았거나,
     room 재검증 중 projection이 다시 닫혀 전송하지 않았으면 `false`
     */
	async emitToReadableChannelUsers(
		io: Server | undefined,
		channelId: number,
		message: {
			event: string;
			payload: unknown;
			excludedSocketId?: string;
			dmAuthorId?: number;
		},

	): Promise<boolean> {
		const {event, payload, excludedSocketId} = message;
		if (!io) {
			return false;
		}

		// 채팅방(room) 멤버십은 projection 기준의 판정 결과이므로, projection이 catch-up 중이면 그 판정을 믿을 수 없다.
		// 그래서 이 구간에서는 아무에게도 전달하지 않는다(fail-closed).
		if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			this.needsRoomSweepAfterReadinessGap = true;
			return false;
		}

		// 닫혀 있던 동안 처리된 회수는 evict 쪽에서 버려졌다. 다시 열린 뒤 첫 전송 전에 로컬 room을 대조해,
		// 주기 sweep(최대 30초)을 기다리는 동안 회수된 사용자가 메시지를 받지 않게 한다.
		if (!(await this.ensureRoomsSweptAfterReadinessGap(io))) {
			return false;
		}

		if (event === 'message' && isSystemMessagePayload(payload)) {
			const [channel] = await this.channelRepository.findByIds([channelId]);
			if (channel?.type === 'VOICE') {
				return this.emitToVoiceLogReaders(io, channelId, message);
			}
		}

		let rooms: string | string[] = `chat:${channelId}`;
		if (event === 'message' && message.dmAuthorId !== undefined) {
			const participants = await this.dmParticipantRepository.findByChannelId(channelId);
			if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
				return false;
			}

			// A single room union covers the gap before the recipient subscribes without duplicating a message after join. (Codex, 2026-12-12T14:44:10Z)
			const recipients = participants.filter(member => member.userId !== message.dmAuthorId && !member.isHidden);
			rooms = [rooms, ...recipients.map(member => `user:${member.userId}`)];
		}

		// `chat:{channelId}` room의 멤버십 자체가 message_read 판정 결과다. 입장할 때 판정하고
		// 권한 회수 시 room에서 제거하므로, 메시지마다 다시 평가하지 않는다. 그 덕분에 메시지마다
		// room의 소켓 목록을 조회하고 판정하는 비용이 생기지 않는다.
		const target = excludedSocketId === undefined ? io.to(rooms) : io.to(rooms).except(excludedSocketId);
		target.emit(event, payload);
		return true;
	}

	async emitChannelEventToVisibleTeamUsers(
		io: Server,
		teamId: number,
		channelId: number,
		message: {
			event: string;
			payload: unknown;
		},

	): Promise<void> {
		const {event, payload} = message;
		const socketIds = await this.captureVisibleTeamSocketIds(io, teamId, channelId);
		for (const socketId of socketIds) {
			io.to(socketId).emit(event, payload);
		}
	}

	/**
    Stale team room 구독자를 제외하고 현재 active 팀 멤버에게만 팀 범위 metadata를 전송한다.
    */
	async emitToActiveTeamUsers(
		io: Server,
		teamId: number,
		event: string,
		payload: unknown,
	): Promise<void> {
		if (!this.projectionReadiness.areReady(CHANNEL_PERMISSION_STREAMS)) {
			return;
		}

		const sockets = await io.in(`team:${teamId}`).fetchSockets();
		const userIds = [...new Set(sockets
			.map(socket => this.socketUserId(socket))
			.filter((userId): userId is number => userId !== null))];
		const members = await this.teamMemberRepository.findByTeamIdsAndUserIds([teamId], userIds);
		const activeUserIds = new Set(members
			.filter(member => member.teamId === teamId)
			.map(member => member.userId));
		for (const socket of sockets) {
			const userId = this.socketUserId(socket);
			if (userId !== null && activeUserIds.has(userId)) {
				socket.emit(event, payload);
			}
		}
	}

	/**
    삭제 전 projection으로 대상 socket을 캡처해 삭제 후에도 비공개 metadata 수신자를 제한한다.
    */
	async captureVisibleTeamSocketIds(
		io: Server,
		teamId: number,
		channelId: number,
	): Promise<string[]> {
		const sockets = await io.in(`team:${teamId}`).fetchSockets();
		const users = sockets
			.map(socket => this.socketUserId(socket))
			.filter((userId): userId is number => userId !== null);
		const access = await this.evaluateVisibilityMany(
			[...new Set(users)].map(userId => ({channelId, userId})),
		);
		return sockets
			.filter(socket => {
				const userId = this.socketUserId(socket);
				return userId !== null && access.get(accessKey(channelId, userId)) === true;
			})
			.map(socket => socket.id);
	}

	async evaluateMany(requests: ChannelReadAccessRequest[]): Promise<Map<string, boolean>> {
		return this.evaluateOrDeny(requests, ['MESSAGE_READ']);
	}

	async evaluateVisibilityMany(requests: ChannelReadAccessRequest[]): Promise<Map<string, boolean>> {
		return this.evaluateOrDeny(requests, ['CHANNEL_METADATA']);
	}
}
