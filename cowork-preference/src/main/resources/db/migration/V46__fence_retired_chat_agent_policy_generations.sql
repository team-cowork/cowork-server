CREATE TABLE tb_chat_agent_policy_generations (
    id UUID PRIMARY KEY,
    retired BOOLEAN NOT NULL DEFAULT false
);

ALTER TABLE tb_team_agent_policy_attempt_acks
    ADD COLUMN dataset_generation UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000000',
    DROP CONSTRAINT tb_team_agent_policy_attempt_acks_pkey,
    ADD PRIMARY KEY (attempt_id, team_id, consumer_service, dataset_generation);
