package com.cowork.preference.domain.setting.model

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.reflect.KClass

data class SettingDefinition<T : Any>(
    val type: KClass<T>,
    val title: String,
    val description: String,
    val defaultValue: T? = null,
    val nullable: Boolean = false,
    val objectKeys: Set<String> = emptySet(),
    val validator: (T, JsonObject) -> String? = { _, _ -> null },
) {

    fun metadata(key: String): SettingMetadata =
        SettingMetadata(key, title, description, typeName, resolve(null), nullable)

    fun validate(key: String, value: Any?, settings: JsonObject): String? {
        if (value == null && nullable) return null
        if (!type.javaObjectType.isInstance(value)) return "$key must be a $typeName"
        return validator(type.javaObjectType.cast(value), settings)?.let { "$key $it" }
    }

    fun filter(value: JsonElement): JsonElement =
        if (value is JsonObject && objectKeys.isNotEmpty()) JsonObject(value.filterKeys { it in objectKeys }) else value

    fun resolve(value: Any?): Any? = value ?: defaultValue

    private val typeName: String
        get() = when (type) {
            Boolean::class -> "boolean"
            Int::class -> "integer"
            String::class -> "string"
            JsonObject::class -> "object"
            else -> type.simpleName ?: "${type.javaObjectType}"
        }
}
