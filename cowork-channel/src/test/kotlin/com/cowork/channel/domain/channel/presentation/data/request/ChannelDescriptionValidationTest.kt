package com.cowork.channel.domain.channel.presentation.data.request

import jakarta.validation.Validation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChannelDescriptionValidationTest {

    private val validator = Validation.buildDefaultValidatorFactory().validator

    private fun createErrors(description: String?) = validator.validate(
        CreateChannelRequest(teamId = 1L, name = "개발", type = "TEXT", viewType = "TEXT", description = description),
    ).map { it.message }

    private fun updateErrors(description: String?) =
        validator.validate(UpdateChannelRequest(description = description)).map { it.message }

    @Test
    fun `500자를 넘는 설명을 거부한다`() {
        listOf("가".repeat(501), "😀".repeat(501)).forEach { description ->
            assertEquals(listOf("채널 설명은 500자를 초과할 수 없습니다."), createErrors(description))
            assertEquals(listOf("채널 설명은 500자를 초과할 수 없습니다."), updateErrors(description))
        }
    }

    @Test
    fun `500자 이하이거나 없는 설명을 허용한다`() {
        listOf(null, "", "가".repeat(500), "😀".repeat(500)).forEach { description ->
            assertEquals(emptyList<String>(), createErrors(description))
            assertEquals(emptyList<String>(), updateErrors(description))
        }
    }
}
