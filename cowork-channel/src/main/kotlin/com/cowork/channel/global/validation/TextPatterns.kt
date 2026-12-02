package com.cowork.channel.global.validation

/** Kotlin `isBlank()`와 같은 문자를 공백으로 보고, 공백이 아닌 문자가 하나라도 있는 값만 통과시킨다. `null`은 검사하지 않는다. */
const val NOT_BLANK_TEXT_PATTERN = "(?s).*[^\\p{javaWhitespace}\\p{Z}].*"
