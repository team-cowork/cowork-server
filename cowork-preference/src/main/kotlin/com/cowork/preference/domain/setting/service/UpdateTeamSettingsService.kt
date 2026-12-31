package com.cowork.preference.domain.setting.service

import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject

interface UpdateTeamSettingsService {
    suspend fun execute(teamId: Long, requester: RequesterContext, settings: JsonObject): JsonObject
}
