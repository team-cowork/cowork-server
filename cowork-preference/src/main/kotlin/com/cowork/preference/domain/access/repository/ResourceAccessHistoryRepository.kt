package com.cowork.preference.domain.access.repository

import org.vaxcer.core.Repository
import org.vaxcer.data.Select

@Repository
interface ResourceAccessHistoryRepository {
    @Select(
        """
        SELECT EXISTS (
            SELECT 1 FROM tb_channel_role_policies WHERE team_id = :teamId AND channel_id = :channelId
            UNION ALL
            SELECT 1 FROM tb_channel_role_policy_tombstones WHERE team_id = :teamId AND channel_id = :channelId
        )
        """,
    )
    suspend fun hasChannelPolicyHistory(teamId: Long, channelId: Long): Boolean

    @Select("SELECT EXISTS (SELECT 1 FROM project_role_definition WHERE project_id = :projectId)")
    suspend fun hasProjectAccessHistory(projectId: Long): Boolean
}
