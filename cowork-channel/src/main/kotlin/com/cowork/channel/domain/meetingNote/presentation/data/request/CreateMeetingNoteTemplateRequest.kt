package com.cowork.channel.domain.meetingNote.presentation.data.request

import com.cowork.channel.global.validation.NOT_BLANK_TEXT_PATTERN
import jakarta.validation.constraints.Pattern
import org.hibernate.validator.constraints.CodePointLength

data class CreateMeetingNoteTemplateRequest(
    @field:Pattern(regexp = NOT_BLANK_TEXT_PATTERN, message = "회의록 템플릿 이름은 공백일 수 없습니다.")
    @field:CodePointLength(max = 100, message = "회의록 템플릿 이름은 100자를 초과할 수 없습니다.")
    val name: String,
)
