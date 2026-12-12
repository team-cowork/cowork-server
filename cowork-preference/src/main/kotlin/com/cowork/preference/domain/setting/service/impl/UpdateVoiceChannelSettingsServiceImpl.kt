package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.exception.ArchivedChannelException
import com.cowork.preference.domain.access.service.ChannelAccessGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.setting.service.UpdateVoiceChannelSettingsService
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class UpdateVoiceChannelSettingsServiceImpl(
    private val preferenceSettingsStore: PreferenceSettingsStore,
    private val channelAccessGuard: ChannelAccessGuard,
) : UpdateVoiceChannelSettingsService {
    override suspend fun execute(channelId: Long, requester: RequesterContext, settings: ObjectNode): ObjectNode {
        if (channelAccessGuard.requireSettingsManager(channelId, requester).archived) throw ArchivedChannelException()
        return preferenceSettingsStore.updateSettings(ResourceType.VOICE_CHANNEL, channelId, settings).getOrThrow()
    }
}
