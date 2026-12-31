package com.cowork.preference.domain.setting.model

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Serializable
data class SettingGroupDefinition(val resourceType: ResourceType, val settings: List<SettingMetadata>)

@Serializable
data class SettingMetadata(
    val key: String,
    val title: String,
    val description: String,
    val type: String,
    @Contextual val defaultValue: Any?,
    val nullable: Boolean,
)
