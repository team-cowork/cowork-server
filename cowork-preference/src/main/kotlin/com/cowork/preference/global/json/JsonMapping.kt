package com.cowork.preference.global.json

import io.vaxcer.web.json.defaultJsonMapper
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

internal val jsonMapper = defaultJsonMapper()

internal fun readJsonObject(source: String): ObjectNode = jsonMapper.readTree(source).asObject()

internal fun JsonNode?.validationValue(): Any? = when {
    this == null || isNull -> null
    isString -> stringValue()
    isBoolean -> booleanValue()
    isNumber -> numberValue()
    else -> this
}
