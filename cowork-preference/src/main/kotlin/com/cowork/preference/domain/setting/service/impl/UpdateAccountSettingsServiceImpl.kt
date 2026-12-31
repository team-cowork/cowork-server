package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.service.AccountOwnershipGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.setting.service.UpdateAccountSettingsService
import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Service

@Service
class UpdateAccountSettingsServiceImpl(private val preferenceSettingsStore: PreferenceSettingsStore) :
    UpdateAccountSettingsService {
    override suspend fun execute(accountId: Long, requester: RequesterContext, settings: JsonObject): JsonObject {
        AccountOwnershipGuard.requireOwner(accountId, requester)
        return preferenceSettingsStore.updateSettings(ResourceType.ACCOUNT, accountId, settings).getOrThrow()
    }
}
