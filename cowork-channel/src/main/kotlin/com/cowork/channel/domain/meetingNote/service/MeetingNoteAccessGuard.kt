package com.cowork.channel.domain.meetingNote.service

import com.cowork.channel.domain.channel.service.ChannelAccessGuard
import com.cowork.channel.domain.channel.service.support.ChannelPermissionSupport
import com.cowork.channel.domain.channelRolePolicy.service.ChannelMessageReadPolicyEvaluator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class MeetingNoteAccessGuard(
    private val channelAccessGuard: ChannelAccessGuard,
    private val channelPermissionSupport: ChannelPermissionSupport,
    private val channelMessageReadPolicyEvaluator: ChannelMessageReadPolicyEvaluator,
) {
    fun requireAttachmentPermission(channelId: Long, userId: Long) {
        val channel = channelAccessGuard.findChannelOrThrow(channelId)
        val teamId = channelAccessGuard.requireTeamChannel(channel)
        channelMessageReadPolicyEvaluator.requirePermission(teamId, userId, channel, "file_attach")
    }

    @Transactional(readOnly = true)
    fun requireChannelAccess(channelId: Long, userId: Long) {
        val channel = channelAccessGuard.findChannelOrThrow(channelId)
        channelAccessGuard.requireTeamChannel(channel)
        channelPermissionSupport.requireChannelAccess(channel, userId)
    }

    /** 채널 보관 및 템플릿 활성화와 쓰기를 직렬화하려면 트랜잭션의 첫 조회에서 채널 행을 잠가야 한다. */
    fun requireWritableChannelAccess(channelId: Long, userId: Long) {
        val channel = channelAccessGuard.findChannelForUpdateOrThrow(channelId)
        channelAccessGuard.requireTeamChannel(channel)
        channelPermissionSupport.requireChannelAccess(channel, userId)
        channelAccessGuard.requireNotArchived(channel)
    }
}
