CREATE TABLE tb_team_agent_policy_attempt_acks (
    attempt_id UUID NOT NULL,
    team_id BIGINT NOT NULL,
    consumer_service VARCHAR(16) NOT NULL CHECK (consumer_service IN ('team', 'channel', 'chat')),
    policy_version TIMESTAMPTZ NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (attempt_id, team_id, consumer_service)
);

COMMENT ON COLUMN tb_team_agent_policy_attempt_acks.team_id IS 'cowork-team.tb_teams.id';

CREATE INDEX idx_tb_team_agent_policy_attempt_acks_received_at
    ON tb_team_agent_policy_attempt_acks (received_at);
