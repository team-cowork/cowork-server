package com.cowork.preference.domain.setting.service

import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject

interface QueryProjectSettingsService {
    suspend fun execute(projectId: Long, requester: RequesterContext): JsonObject
}
