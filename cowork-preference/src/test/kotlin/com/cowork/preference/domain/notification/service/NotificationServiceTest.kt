package com.cowork.preference.domain.notification.service

import com.cowork.preference.domain.access.service.ChannelAccessGuard
import com.cowork.preference.domain.notification.model.ChannelNotificationPreference
import com.cowork.preference.domain.notification.model.ChannelNotificationSettings
import com.cowork.preference.domain.notification.model.NotificationLevel
import com.cowork.preference.domain.notification.repository.NotificationRepository
import com.cowork.preference.domain.notification.service.impl.QueryChannelNotificationServiceImpl
import com.cowork.preference.domain.notification.service.impl.UpdateChannelNotificationServiceImpl
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.time.OffsetDateTime

class NotificationServiceTest {

    private lateinit var repository: NotificationRepository
    private lateinit var outboxRepository: PreferenceOutboxRepository
    private val transactionManager = mockk<PreferenceTransactionManager>()
    private val requester = RequesterContext(11L)
    private val channelAccessGuard = mockk<ChannelAccessGuard>(relaxed = true)
    private lateinit var query: QueryChannelNotificationService
    private lateinit var update: UpdateChannelNotificationService

    @BeforeEach
    fun setUp() {
        repository = mockk()
        outboxRepository = mockk(relaxed = true)
        query = QueryChannelNotificationServiceImpl(channelAccessGuard, repository)
        update =
            UpdateChannelNotificationServiceImpl(channelAccessGuard, repository, transactionManager, outboxRepository)
    }

    @Nested
    inner class GetNotification {

        @Test
        fun `알림이 꺼진 채널 설정을 반환한다`() = runBlocking {
            coEvery { repository.findByAccountIdAndChannelId(11L, 22L) } returns
                ChannelNotificationPreference(
                    11L,
                    22L,
                    ChannelNotificationSettings(NotificationLevel.NONE),
                    OffsetDateTime.parse("2026-08-30T01:02:03Z"),
                )

            assertEquals(
                settings(notification = false, level = "NONE", mutedUntil = null),
                query.execute(requester, 11L, 22L).toJson(),
            )
        }

        @Test
        fun `저장된 채널 설정이 없으면 계정과 팀 수준을 따르는 DEFAULT를 반환한다`() = runBlocking {
            coEvery { repository.findByAccountIdAndChannelId(11L, 22L) } returns null

            assertEquals(
                settings(notification = true, level = "DEFAULT", mutedUntil = null),
                query.execute(requester, 11L, 22L).toJson(),
            )
        }
    }

    @Nested
    inner class UpdateNotification {

        @Test
        fun `알림 값을 끄면 정규화된 설정을 저장하고 반환한다`() = runBlocking {
            val requested = buildJsonObject {
                put("notification", false)
                put("unknown", true)
            }
            val normalized = settings(notification = false, level = "NONE", mutedUntil = null)
            stubSave(NotificationLevel.NONE, null)

            val result = update.execute(requester, 11L, 22L, requested)

            assertEquals(normalized, result.toJson())
        }

        @Test
        fun `알림 수준과 음소거 시각을 함께 보내면 알림 수준이 notification 값보다 우선한다`() = runBlocking {
            val requested = buildJsonObject {
                put("notification", false)
                put("notification_level", "MENTIONS")
                put("muted_until", "2026-09-01T00:00:00Z")
            }
            val normalized = settings(notification = true, level = "MENTIONS", mutedUntil = "2026-09-01T00:00:00Z")
            stubSave(NotificationLevel.MENTIONS, Instant.parse("2026-09-01T00:00:00Z"))

            val result = update.execute(requester, 11L, 22L, requested)

            assertEquals(normalized, result.toJson())
        }

        @Test
        fun `음소거 시각만 보내면 알림 수준은 DEFAULT로 저장한다`() = runBlocking {
            val requested = buildJsonObject { put("muted_until", "2026-09-01T00:00:00Z") }
            val normalized = settings(notification = true, level = "DEFAULT", mutedUntil = "2026-09-01T00:00:00Z")
            stubSave(null, Instant.parse("2026-09-01T00:00:00Z"))

            val result = update.execute(requester, 11L, 22L, requested)

            assertEquals(normalized, result.toJson())
        }

        @Test
        fun `지원하지 않는 알림 수준이면 저장하지 않는다`() {
            val requested = buildJsonObject { put("notification_level", "SOMETIMES") }

            assertThrows<IllegalArgumentException> {
                runBlocking { update.execute(requester, 11L, 22L, requested) }
            }
            coVerify(exactly = 0) { repository.save(any(), any(), any()) }
        }

        @Test
        fun `음소거 시각이 ISO-8601이 아니면 저장하지 않는다`() {
            val requested = buildJsonObject { put("muted_until", "tomorrow") }

            assertThrows<IllegalArgumentException> {
                runBlocking { update.execute(requester, 11L, 22L, requested) }
            }
            coVerify(exactly = 0) { repository.save(any(), any(), any()) }
        }

        private fun stubSave(level: NotificationLevel?, mutedUntil: Instant?) {
            coEvery { transactionManager.write<Unit>(any()) } coAnswers {
                firstArg<suspend () -> Unit>().invoke()
            }
            val settings = ChannelNotificationSettings(level, mutedUntil)
            coEvery { repository.save(11L, 22L, settings) } returns
                ChannelNotificationPreference(
                    accountId = 11L,
                    channelId = 22L,
                    settings = settings,
                    stateOccurredAt = OffsetDateTime.parse("2026-08-30T01:02:03Z"),
                )
        }
    }

    private fun settings(notification: Boolean, level: String, mutedUntil: String?): JsonObject = buildJsonObject {
        put("notification", notification)
        put("notification_level", level)
        put("muted_until", mutedUntil)
    }
}
