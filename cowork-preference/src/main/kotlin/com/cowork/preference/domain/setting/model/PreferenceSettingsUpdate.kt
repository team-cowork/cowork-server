package com.cowork.preference.domain.setting.model

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

data class PreferenceSettingsUpdate(
    val settings: ObjectNode,
    val previousStatus: String?,
    val updatedAt: Instant,
    val stateOccurredAt: Instant,
)
