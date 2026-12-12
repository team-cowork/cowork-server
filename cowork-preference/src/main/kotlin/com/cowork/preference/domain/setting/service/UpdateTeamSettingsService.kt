package com.cowork.preference.domain.setting.service

import com.cowork.preference.global.security.RequesterContext
import tools.jackson.databind.node.ObjectNode

interface UpdateTeamSettingsService {
    suspend fun execute(teamId: Long, requester: RequesterContext, settings: ObjectNode): ObjectNode
}
