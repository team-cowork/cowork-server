ALTER TABLE tb_team_setting_projections
    ADD COLUMN agent_access_allowed BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN agent_policy_ack_pending_at DATETIME(6),
    ADD INDEX idx_tb_team_setting_projections_agent_policy_ack_pending_at (agent_policy_ack_pending_at);
