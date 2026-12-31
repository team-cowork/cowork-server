package com.cowork.preference.domain.setting.service

import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject

interface QueryTextChannelSettingsService {
    suspend fun execute(channelId: Long, requester: RequesterContext): JsonObject
}
