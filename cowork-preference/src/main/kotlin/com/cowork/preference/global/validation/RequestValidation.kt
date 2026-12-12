package com.cowork.preference.global.validation

import jakarta.validation.Validator

fun Validator.requireValid(request: Any) {
    validate(request).firstOrNull()?.let { throw IllegalArgumentException(it.message) }
}
