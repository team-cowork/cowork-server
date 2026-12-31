package com.cowork.preference.global.json

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.vaxcer.web.json.KotlinxJsonCodec
import java.math.BigDecimal
import kotlin.reflect.typeOf

internal val emptyJsonObject = JsonObject(emptyMap())

// Json.parseToJsonElement accepts malformed unquoted literals such as `tru`, so read through the codec that validates
// request bodies. (Claude, 2026-12-31T03:59:17Z)
private val strictCodec = KotlinxJsonCodec()
private val jsonObjectType = typeOf<JsonObject>()

internal fun readJsonObject(source: String): JsonObject =
    strictCodec.read(source.encodeToByteArray(), jsonObjectType) as JsonObject

internal val JsonElement?.isNullOrMissing: Boolean
    get() = this == null || this is JsonNull

internal fun JsonElement?.orNull(): JsonElement? = takeUnless { it is JsonNull }

// The kotlinx accessors also convert quoted values, and longOrNull accepts exponents. These return a value only for the
// exact JSON type. (Claude, 2026-12-31T03:59:17Z)
internal fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonElement?.booleanOrNull(): Boolean? = unquoted()?.toBooleanStrictOrNull()

internal fun JsonElement?.integerOrNull(): Long? = unquoted()?.toLongOrNull()

/** Accepts any JSON number that equals an Int, including `2.0`. (Claude, 2026-12-31T04:13:00Z) */
internal fun JsonElement?.wholeIntOrNull(): Int? =
    unquoted()?.toBigDecimalOrNull()?.let { runCatching(it::intValueExact).getOrNull() }

internal fun JsonElement?.validationValue(): Any? {
    val literal = unquoted() ?: return stringOrNull() ?: orNull()
    return literal.toBooleanStrictOrNull() ?: literal.toIntOrNull() ?: literal.toLongOrNull() ?: BigDecimal(literal)
}

private fun JsonElement?.unquoted(): String? =
    (this as? JsonPrimitive)?.takeUnless { it.isString || it is JsonNull }?.content
