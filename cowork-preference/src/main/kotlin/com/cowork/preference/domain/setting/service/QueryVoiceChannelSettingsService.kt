package com.cowork.preference.domain.setting.service

import com.cowork.preference.global.security.RequesterContext
import tools.jackson.databind.node.ObjectNode

interface QueryVoiceChannelSettingsService {
    suspend fun execute(channelId: Long, requester: RequesterContext): ObjectNode
}
