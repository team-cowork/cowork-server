package com.cowork.preference.domain.webhook.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NewWebhookTest {
    @Test
    fun `멱등성 해시 대상 문자열은 기존에 저장한 해시의 표기를 유지한다`() {
        val input = NewWebhook("봇\u001b\n\"\\u001b", "https://example.com/a", isSecure = true, isActive = false)

        assertEquals(
            """{"name":"봇\u001B\n\"\\u001b","avatarUrl":"https://example.com/a","isSecure":true,"isActive":false}""",
            input.idempotencyPayload(),
        )
        assertEquals(
            """{"name":"bot","avatarUrl":null,"isSecure":false,"isActive":true}""",
            NewWebhook("bot", null, isSecure = false, isActive = true).idempotencyPayload(),
        )
    }
}
