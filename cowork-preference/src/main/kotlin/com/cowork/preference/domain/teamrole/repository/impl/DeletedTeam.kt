package com.cowork.preference.domain.teamrole.repository.impl

import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.EntityTable

// A row permanently blocks new roles for the team. (Claude, 2026-12-31T04:06:25Z)
internal data class DeletedTeam(val teamId: Long)

internal fun DatabaseClient.deletedTeams(): EntityTable<DeletedTeam, Long> =
    table("tb_team_role_domain_tombstones", DeletedTeam::teamId)
