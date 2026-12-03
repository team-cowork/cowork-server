CREATE TABLE tb_chat_agent_policy_generations (
    id UUID PRIMARY KEY,
    retired BOOLEAN NOT NULL DEFAULT false
);

CREATE TABLE tb_team_agent_policy_attempt_acks (
    attempt_id UUID NOT NULL,
    team_id BIGINT NOT NULL,
    consumer_service VARCHAR(16) NOT NULL CHECK (consumer_service IN ('team', 'channel', 'chat')),
    policy_version TIMESTAMPTZ NOT NULL,
    dataset_generation UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000000',
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (attempt_id, team_id, consumer_service, dataset_generation)
);

COMMENT ON COLUMN tb_team_agent_policy_attempt_acks.team_id IS 'cowork-team.tb_teams.id';

CREATE INDEX idx_tb_team_agent_policy_attempt_acks_received_at
    ON tb_team_agent_policy_attempt_acks (received_at);

CREATE TABLE tb_team_agent_policy_ack_quarantine (
    topic VARCHAR(128) NOT NULL,
    partition_id INT NOT NULL,
    record_offset BIGINT NOT NULL,
    record_key TEXT,
    payload TEXT,
    reason TEXT NOT NULL,
    PRIMARY KEY (topic, partition_id, record_offset)
);
