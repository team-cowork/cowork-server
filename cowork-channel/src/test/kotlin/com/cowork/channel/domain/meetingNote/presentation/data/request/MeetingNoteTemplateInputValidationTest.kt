package com.cowork.channel.domain.meetingNote.presentation.data.request

import jakarta.validation.Validation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MeetingNoteTemplateInputValidationTest {

    private val validator = Validation.buildDefaultValidatorFactory().validator

    private fun errors(request: Any) = validator.validate(request).map { it.message }

    @Test
    fun `100자를 넘는 템플릿 이름을 거부한다`() {
        val name = "가".repeat(101)
        val message = listOf("회의록 템플릿 이름은 100자를 초과할 수 없습니다.")

        assertEquals(message, errors(CreateMeetingNoteTemplateRequest(name)))
        assertEquals(message, errors(UpdateMeetingNoteTemplateRequest(name)))
    }

    @Test
    fun `100자를 넘는 섹션 제목을 거부한다`() {
        val title = "😀".repeat(101)
        val message = listOf("템플릿 섹션 제목은 100자를 초과할 수 없습니다.")

        assertEquals(message, errors(CreateTemplateSectionRequest(title = title, type = "TEXT")))
        assertEquals(message, errors(UpdateTemplateSectionRequest(title = title)))
    }

    @Test
    fun `255자를 넘는 입력 안내문을 거부한다`() {
        val placeholder = "가".repeat(256)
        val message = listOf("템플릿 섹션 입력 안내문은 255자를 초과할 수 없습니다.")

        assertEquals(
            message,
            errors(CreateTemplateSectionRequest(title = "안건", type = "TEXT", placeholder = placeholder)),
        )
        assertEquals(message, errors(UpdateTemplateSectionRequest(placeholder = placeholder)))
    }

    @Test
    fun `한도까지의 입력을 허용한다`() {
        assertEquals(emptyList<String>(), errors(CreateMeetingNoteTemplateRequest("가".repeat(100))))
        assertEquals(emptyList<String>(), errors(UpdateMeetingNoteTemplateRequest("😀".repeat(100))))
        assertEquals(
            emptyList<String>(),
            errors(CreateTemplateSectionRequest(title = "가".repeat(100), type = "TEXT", placeholder = "가".repeat(255))),
        )
        assertEquals(
            emptyList<String>(),
            errors(UpdateTemplateSectionRequest(title = "😀".repeat(100), placeholder = "😀".repeat(255))),
        )
    }

    @Test
    fun `공백만 있는 템플릿 이름과 섹션 제목을 거부한다`() {
        listOf("", " \t", "\u3000").forEach { blank ->
            val nameMessage = listOf("회의록 템플릿 이름은 공백일 수 없습니다.")
            val titleMessage = listOf("템플릿 섹션 제목은 공백일 수 없습니다.")

            assertEquals(nameMessage, errors(CreateMeetingNoteTemplateRequest(blank)))
            assertEquals(nameMessage, errors(UpdateMeetingNoteTemplateRequest(blank)))
            assertEquals(titleMessage, errors(CreateTemplateSectionRequest(title = blank, type = "TEXT")))
            assertEquals(titleMessage, errors(UpdateTemplateSectionRequest(title = blank)))
        }
    }

    @Test
    fun `섹션 수정에서 제목을 생략하면 검사하지 않는다`() {
        assertEquals(emptyList<String>(), errors(UpdateTemplateSectionRequest(title = null)))
    }
}
