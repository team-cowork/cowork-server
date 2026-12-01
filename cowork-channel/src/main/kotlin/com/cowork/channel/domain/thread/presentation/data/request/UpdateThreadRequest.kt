package com.cowork.channel.domain.thread.presentation.data.request

import org.hibernate.validator.constraints.CodePointLength

data class UpdateThreadRequest(
    @field:CodePointLength(max = 100, message = "스레드 이름은 100자를 초과할 수 없습니다.")
    val name: String? = null,
    val isArchived: Boolean? = null,
)
