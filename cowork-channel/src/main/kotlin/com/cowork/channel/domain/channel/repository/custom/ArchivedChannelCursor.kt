package com.cowork.channel.domain.channel.repository.custom

import java.time.LocalDateTime

data class ArchivedChannelCursor(val archivedAt: LocalDateTime, val id: Long)
