-- Preference gave every legacy ADMIN member the managed admin policy, so the membership label becomes MEMBER.
UPDATE tb_team_members
SET role = 'MEMBER'
WHERE role = 'ADMIN';

-- The startup snapshot republishes these states with a newer version, so consumers apply the MEMBER label.
-- authorization_version is assigned first and reads the original state_occurred_at.
UPDATE tb_team_member_event_states
SET role = 'MEMBER',
    authorization_version = state_occurred_at + INTERVAL 1 MICROSECOND,
    state_occurred_at = state_occurred_at + INTERVAL 1 MICROSECOND
WHERE role = 'ADMIN';

ALTER TABLE tb_team_member_event_states
    DROP CHECK ck_tb_team_member_event_states_role,
    ADD CONSTRAINT ck_tb_team_member_event_states_role CHECK (role IN ('OWNER', 'MEMBER'));
