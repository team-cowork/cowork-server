package com.cowork.channel.domain.meetingNote.presentation.data.request

import org.hibernate.validator.constraints.CodePointLength

data class CreateMeetingNoteTemplateRequest(
    @field:CodePointLength(max = 100, message = "회의록 템플릿 이름은 100자를 초과할 수 없습니다.")
    val name: String,
)
