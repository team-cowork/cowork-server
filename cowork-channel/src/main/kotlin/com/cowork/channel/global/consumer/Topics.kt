package com.cowork.channel.global.consumer

object Topics {
    const val PREFERENCE_TEAM_SETTING_STATE = "preference.team-setting.state.v1"
    const val PROJECT_EVENT = "project.event.v2"
    const val TEAM_MEMBER_EVENT = "team.member.event"
    const val TEAM_LIFECYCLE = "team.lifecycle"
    const val PREFERENCE_TEAM_ROLE_CHANGED = "preference.team-role.state.v2"
    const val PREFERENCE_PROJECT_ACCESS_STATE = "preference.project-access.state.v1"
    const val PREFERENCE_CHANNEL_ACCESS_STATE = "preference.channel-access.state.v1"
    const val CHANNEL_ROLE_POLICY_COMMAND = "preference.channel-role-policy.command.v2"
    const val CHANNEL_ROLE_POLICY_CHANGED = "preference.channel-role-policy.state.v2"
    const val CHANNEL_ROLE_POLICY_COMMAND_RESULT = "preference.channel-role-policy.result.v2"
    const val CHANNEL_ROLE_POLICY_COMMAND_RESULT_DLT = "preference.channel-role-policy.result.v2-dlt"
}
