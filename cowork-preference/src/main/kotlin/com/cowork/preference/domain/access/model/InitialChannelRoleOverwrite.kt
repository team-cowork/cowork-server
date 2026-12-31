package com.cowork.preference.domain.access.model

import kotlinx.serialization.json.JsonObject

data class InitialChannelRoleOverwrite(val roleId: Long, val permissions: JsonObject)
