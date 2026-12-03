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

    @Test
    fun `빈 이름과 공백만 있는 이름을 거부한다`() {
        listOf("", "   ", "\n\t", "\u3000").forEach { name ->
            assertEquals(listOf("스레드 이름은 공백일 수 없습니다."), createErrors(name))
            assertEquals(listOf("스레드 이름은 공백일 수 없습니다."), updateErrors(name))
        }
    }

    @Test
    fun `앞뒤 공백이나 줄바꿈이 있어도 글자가 있으면 허용한다`() {
        listOf(" 회의 ", "첫 줄\n둘째 줄").forEach { name ->
            assertEquals(emptyList<String>(), createErrors(name))
            assertEquals(emptyList<String>(), updateErrors(name))
        }
    }
}
