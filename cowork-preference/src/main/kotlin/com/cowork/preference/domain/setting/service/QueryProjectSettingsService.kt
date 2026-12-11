package com.cowork.preference.domain.setting.service

import com.cowork.preference.global.security.RequesterContext
import tools.jackson.databind.node.ObjectNode

interface QueryProjectSettingsService {
    suspend fun execute(projectId: Long, requester: RequesterContext): ObjectNode
}
