CREATE TABLE tb_team_agent_access_projections (
    team_id BIGINT NOT NULL COMMENT 'cowork-team.tb_teams.id',
    agent_access_allowed BOOLEAN NOT NULL,
    source_occurred_at DATETIME(6) NOT NULL,
    agent_policy_ack_pending_at DATETIME(6),
    PRIMARY KEY (team_id),
    KEY idx_tb_team_agent_access_projections_agent_policy_ack_pending_at (agent_policy_ack_pending_at)
);
