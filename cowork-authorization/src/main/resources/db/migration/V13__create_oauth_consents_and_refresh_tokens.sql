CREATE TABLE `tb_oauth_consents` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT 'cowork-user의 tb_accounts.id',
  `client_id` varchar(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  `client_name` varchar(200) NOT NULL,
  `scopes` varchar(255) NOT NULL COMMENT '공백으로 구분한 scope 목록',
  `resource` varchar(512) NOT NULL,
  `consented_at` datetime(6) NOT NULL,
  `last_used_at` datetime(6) DEFAULT NULL,
  `revoked_at` datetime(6) DEFAULT NULL,
  `active` tinyint GENERATED ALWAYS AS (IF(`revoked_at` IS NULL, 1, NULL)) VIRTUAL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_tb_oauth_consents_active` (`user_id`, `client_id`, `active`),
  KEY `idx_tb_oauth_consents_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `tb_oauth_refresh_tokens` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `consent_id` bigint NOT NULL,
  `token_hash` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `scopes` varchar(255) NOT NULL COMMENT '공백으로 구분한 scope 목록',
  `resource` varchar(512) NOT NULL,
  `expires_at` datetime(6) NOT NULL,
  `replaced_at` datetime(6) DEFAULT NULL,
  `revoked_at` datetime(6) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_tb_oauth_refresh_tokens_token_hash` (`token_hash`),
  KEY `idx_tb_oauth_refresh_tokens_consent_id` (`consent_id`),
  KEY `idx_tb_oauth_refresh_tokens_expires_at` (`expires_at`),
  CONSTRAINT `fk_tb_oauth_refresh_tokens_consent` FOREIGN KEY (`consent_id`) REFERENCES `tb_oauth_consents` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
