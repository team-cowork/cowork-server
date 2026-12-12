package com.cowork.preference.domain.projectrole.repository

import java.time.Instant

interface ProjectAccessStateRepository {
    suspend fun refresh(projectId: Long, accountId: Long? = null)

    suspend fun refreshTeam(teamId: Long, accountId: Long? = null)

    suspend fun removeTeamAssignments(teamId: Long, accountId: Long?, cutoff: Instant? = null)

    suspend fun publishSnapshot()
}
