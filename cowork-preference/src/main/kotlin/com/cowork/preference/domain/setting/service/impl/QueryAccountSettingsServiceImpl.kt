package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.service.AccountOwnershipGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.domain.setting.service.QueryAccountSettingsService
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Service
import tools.jackson.databind.node.ObjectNode

@Service
class QueryAccountSettingsServiceImpl(private val preferenceSettingsStore: PreferenceSettingsStore) :
    QueryAccountSettingsService {
    override suspend fun execute(accountId: Long, requester: RequesterContext): ObjectNode {
        AccountOwnershipGuard.requireOwner(accountId, requester)
        return preferenceSettingsStore.getSettings(ResourceType.ACCOUNT, accountId)
    }
}
