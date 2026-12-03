CREATE TABLE tb_team_agent_access_projections (
    team_id BIGINT NOT NULL COMMENT 'cowork-team.tb_teams.id',
    agent_access_allowed BOOLEAN NOT NULL,
    source_occurred_at DATETIME(6) NOT NULL,
    PRIMARY KEY (team_id)
);

CREATE TABLE tb_team_agent_policy_attempts (
    attempt_id CHAR(36) NOT NULL,
    team_id BIGINT NOT NULL COMMENT 'cowork-team.tb_teams.id',
    policy_version DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (attempt_id),
    KEY idx_tb_team_agent_policy_attempts_expires_at (expires_at)
);
