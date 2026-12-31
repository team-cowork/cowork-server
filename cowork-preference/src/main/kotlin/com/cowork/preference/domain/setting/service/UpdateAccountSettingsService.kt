package com.cowork.preference.domain.setting.service

import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject

interface UpdateAccountSettingsService {
    suspend fun execute(accountId: Long, requester: RequesterContext, settings: JsonObject): JsonObject
}
