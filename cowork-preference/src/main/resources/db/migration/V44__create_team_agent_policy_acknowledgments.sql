CREATE TABLE tb_team_agent_policy_acknowledgments (
    team_id BIGINT NOT NULL,
    consumer_service VARCHAR(16) NOT NULL,
    policy_version TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (team_id, consumer_service),
    CONSTRAINT chk_tb_team_agent_policy_acknowledgments_consumer_service
        CHECK (consumer_service IN ('team', 'channel', 'chat'))
);

COMMENT ON COLUMN tb_team_agent_policy_acknowledgments.team_id IS 'cowork-team.tb_teams.id';

CREATE TABLE tb_team_agent_policy_ack_quarantine (
    topic VARCHAR(128) NOT NULL,
    partition_id INT NOT NULL,
    record_offset BIGINT NOT NULL,
    record_key TEXT,
    payload TEXT,
    reason TEXT NOT NULL,
    PRIMARY KEY (topic, partition_id, record_offset)
);
