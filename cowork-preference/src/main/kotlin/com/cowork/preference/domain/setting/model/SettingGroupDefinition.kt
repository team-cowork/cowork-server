package com.cowork.preference.domain.setting.model

data class SettingGroupDefinition(val resourceType: ResourceType, val settings: List<SettingMetadata>)

data class SettingMetadata(
    val key: String,
    val title: String,
    val description: String,
    val type: String,
    val defaultValue: Any?,
    val nullable: Boolean,
)
