package com.cowork.preference.domain.setting.service

import com.cowork.preference.global.security.RequesterContext
import tools.jackson.databind.node.ObjectNode

interface QueryTeamSettingsService {
    suspend fun execute(teamId: Long, requester: RequesterContext): ObjectNode
}
