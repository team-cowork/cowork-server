package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.service.ChannelAccessGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.setting.service.QueryTextChannelSettingsService
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class QueryTextChannelSettingsServiceImpl(
    private val preferenceSettingsStore: PreferenceSettingsStore,
    private val channelAccessGuard: ChannelAccessGuard,
) : QueryTextChannelSettingsService {
    override suspend fun execute(channelId: Long, requester: RequesterContext): ObjectNode {
        channelAccessGuard.requireChannelAccess(channelId, requester.userId)
        return preferenceSettingsStore.getSettings(ResourceType.TEXT_CHANNEL, channelId)
    }
}
