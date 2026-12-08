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

    /**
     * Lock the channel row in the transaction's first query to serialize writes with archiving and template activation.
     * (Sean-mn, 2026-12-07T18:24:02Z)
     */
    fun requireWritableChannelAccess(channelId: Long, userId: Long) {
        val channel = channelAccessGuard.findChannelForUpdateOrThrow(channelId)
        channelAccessGuard.requireTeamChannel(channel)
        channelPermissionSupport.requireChannelAccess(channel, userId)
        channelAccessGuard.requireNotArchived(channel)
    }
}
