package com.cowork.channel.domain.meetingNote.presentation.data.request

import com.cowork.channel.global.validation.NOT_BLANK_TEXT_PATTERN
import jakarta.validation.constraints.Pattern
import org.hibernate.validator.constraints.CodePointLength

data class UpdateTemplateSectionRequest(
    @field:Pattern(regexp = NOT_BLANK_TEXT_PATTERN, message = "템플릿 섹션 제목은 공백일 수 없습니다.")
    @field:CodePointLength(max = 100, message = "템플릿 섹션 제목은 100자를 초과할 수 없습니다.")
    val title: String? = null,
    val type: String? = null,
    @field:CodePointLength(max = 255, message = "템플릿 섹션 입력 안내문은 255자를 초과할 수 없습니다.")
    val placeholder: String? = null,
    val isRequired: Boolean? = null,
)
