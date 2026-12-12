package com.cowork.preference.domain.setting.model

import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode
import kotlin.reflect.KClass

data class SettingDefinition<T : Any>(
    val type: KClass<T>,
    val title: String,
    val description: String,
    val defaultValue: T? = null,
    val nullable: Boolean = false,
    val objectKeys: Set<String> = emptySet(),
    val validator: (T, ObjectNode) -> String? = { _, _ -> null },
) {

    fun metadata(key: String): SettingMetadata =
        SettingMetadata(key, title, description, typeName, resolve(null), nullable)

    fun validate(key: String, value: Any?, settings: ObjectNode): String? {
        if (value == null && nullable) return null
        if (!type.javaObjectType.isInstance(value)) return "$key must be a $typeName"
        return validator(type.javaObjectType.cast(value), settings)?.let { "$key $it" }
    }

    fun filter(value: JsonNode): JsonNode =
        if (value is ObjectNode && objectKeys.isNotEmpty()) value.deepCopy().retain(objectKeys) else value

    fun resolve(value: Any?): Any? = value ?: when (val default = defaultValue) {
        is ObjectNode -> default.deepCopy()
        else -> default
    }

    private val typeName: String
        get() = when (type) {
            Boolean::class -> "boolean"
            Int::class -> "integer"
            String::class -> "string"
            ObjectNode::class -> "object"
            else -> type.simpleName ?: "${type.javaObjectType}"
        }
}
