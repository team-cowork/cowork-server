package com.cowork.preference.domain.setting.service

import com.cowork.preference.domain.setting.model.SettingGroupDefinition

interface QuerySettingDefinitionsService {
    fun execute(): List<SettingGroupDefinition>
}
