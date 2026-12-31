package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.setting.model.SettingGroupDefinition
import com.cowork.preference.domain.setting.model.SettingSchema
import com.cowork.preference.domain.setting.service.QuerySettingDefinitionsService
import org.vaxcer.core.Service

@Service
class QuerySettingDefinitionsServiceImpl : QuerySettingDefinitionsService {
    override fun execute(): List<SettingGroupDefinition> = SettingSchema.definitions()
}
