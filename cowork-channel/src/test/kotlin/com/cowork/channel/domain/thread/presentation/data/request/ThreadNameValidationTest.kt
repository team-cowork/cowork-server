package com.cowork.channel.domain.thread.presentation.data.request

import jakarta.validation.Validation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ThreadNameValidationTest {

    private val validator = Validation.buildDefaultValidatorFactory().validator

    private fun createErrors(name: String) =
        validator.validate(CreateThreadRequest(name = name, parentMessageId = "message")).map { it.message }

    private fun updateErrors(name: String?) = validator.validate(UpdateThreadRequest(name = name)).map { it.message }

    @Test
    fun `100자를 넘는 이름을 거부한다`() {
        listOf("가".repeat(101), "😀".repeat(101)).forEach { name ->
            assertEquals(listOf("스레드 이름은 100자를 초과할 수 없습니다."), createErrors(name))
            assertEquals(listOf("스레드 이름은 100자를 초과할 수 없습니다."), updateErrors(name))
        }
    }

    @Test
    fun `100자 이하인 이름을 허용한다`() {
        listOf("가".repeat(100), "😀".repeat(100)).forEach { name ->
            assertEquals(emptyList<String>(), createErrors(name))
            assertEquals(emptyList<String>(), updateErrors(name))
        }
        assertEquals(emptyList<String>(), updateErrors(null))
    }
}
