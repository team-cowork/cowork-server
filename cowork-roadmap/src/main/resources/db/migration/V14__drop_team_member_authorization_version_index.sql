-- Team member events always carry authorization versions, so readiness no longer scans for missing versions.
DROP INDEX idx_tb_team_member_projections_authorization_version_active ON tb_team_member_projections;
