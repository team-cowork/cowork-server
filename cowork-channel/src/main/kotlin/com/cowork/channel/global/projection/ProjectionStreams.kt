package com.cowork.channel.global.projection

import com.cowork.channel.global.consumer.TeamAccessState
import com.cowork.channel.global.consumer.Topics
import org.springframework.stereotype.Component

@Component
class ProjectionStreams {
    val project = ProjectionStream("cowork-channel.project-event", Topics.PROJECT_EVENT, "cowork-project")
    val teamMember = ProjectionStream("cowork-channel.team-member", Topics.TEAM_MEMBER_EVENT, "cowork-team")
    val teamLifecycle = ProjectionStream("cowork-channel.team-lifecycle", Topics.TEAM_LIFECYCLE, "cowork-team")
    val teamSetting = ProjectionStream(
        "cowork-channel.team-setting-projection",
        Topics.PREFERENCE_TEAM_SETTING_STATE,
        "cowork-preference",
    )
    val teamAccess = ProjectionStream(TeamAccessState.GROUP, TeamAccessState.TOPIC, "cowork-preference")
    val teamRole = ProjectionStream(
        "cowork-channel.team-role-projection",
        Topics.PREFERENCE_TEAM_ROLE_CHANGED,
        "cowork-preference",
    )
    val channelRolePolicy = ProjectionStream(
        "cowork-channel.channel-role-policy-projection",
        Topics.CHANNEL_ROLE_POLICY_CHANGED,
        "cowork-preference",
    )

    /** 채널 보관 권한에만 쓰므로 전역 readiness에서 제외하고 보관 권한 검사에서 따로 확인한다. */
    val projectAccess = ProjectionStream(
        "cowork-channel.project-access-projection",
        Topics.PREFERENCE_PROJECT_ACCESS_STATE,
        "cowork-preference",
    )
    val channelAccess = ProjectionStream(
        "cowork-channel.channel-access-projection",
        Topics.PREFERENCE_CHANNEL_ACCESS_STATE,
        "cowork-preference",
    )
    val required: Set<ProjectionStream> =
        setOf(project, teamMember, teamLifecycle, teamAccess, teamRole, channelRolePolicy, channelAccess)

    /**
     * 채널 lifecycle 상태를 변경할 수 있는 upstream stream이다. cowork-preference 정책 snapshot이
     * channel.event.v2를 기다리므로 preference stream까지 기다리면 cold start가 순환 대기한다.
     */
    val channelStateUpstream: Set<ProjectionStream> = setOf(teamMember, teamLifecycle)
}
