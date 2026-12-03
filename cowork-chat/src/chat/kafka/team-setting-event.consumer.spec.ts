import {isTeamSettingEvent} from './team-setting-event.consumer.js';

const event = (overrides: Record<string, unknown> = {}) => ({
	schemaVersion: 1,
	eventType: 'UPSERT',
	teamId: 10,
	defaultNotificationLevel: null,
	nicknameFormatEnforced: false,
	nicknameFormatExample: null,
	tagSpamBlock: true,
	occurredAt: '2026-10-23T01:02:03.000001Z',
	snapshot: false,
	...overrides,
});

describe('isTeamSettingEvent', () => {
	it('태그 스팸 차단 값을 포함한 레코드를 받는다', () => {
		expect(isTeamSettingEvent(event())).toBe(true);
	});

	it('확인 요청은 ID와 만료 시각과 두 정책 값이 있을 때만 받는다', () => {
		const attempt = {
			agentPolicyAttemptId: 'a81ab08f-bf37-4ae3-8cfd-cc0e78029c75',
			agentPolicyAttemptExpiresAt: '2026-12-02T00:01:00.000Z',
			agentAccessAllowed: false,
			agentWriteAllowed: true,
		};
		expect(isTeamSettingEvent(event(attempt))).toBe(true);
		expect(isTeamSettingEvent(event({...attempt, agentPolicyAttemptExpiresAt: undefined}))).toBe(false);
		expect(isTeamSettingEvent(event({...attempt, agentAccessAllowed: undefined}))).toBe(false);
	});

	it('잘못된 차단 값이나 다른 계약의 레코드는 거부한다', () => {
		for (const overrides of [
			{tagSpamBlock: 'true'},
			{schemaVersion: 2},
			{eventType: 'DELETE'},
			{teamId: 0},
			{occurredAt: 'yesterday'},
		]) {
			expect(isTeamSettingEvent(event(overrides))).toBe(false);
		}
	});
});
