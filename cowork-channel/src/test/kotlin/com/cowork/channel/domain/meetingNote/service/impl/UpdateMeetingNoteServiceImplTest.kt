package com.cowork.channel.domain.meetingNote.service.impl

import com.cowork.channel.domain.meetingNote.entity.MeetingNote
import com.cowork.channel.domain.meetingNote.entity.MeetingNoteAttachment
import com.cowork.channel.domain.meetingNote.event.MeetingNoteAttachmentPublisher
import com.cowork.channel.domain.meetingNote.presentation.data.request.MeetingNoteAttachmentRequest
import com.cowork.channel.domain.meetingNote.presentation.data.request.UpdateMeetingNoteRequest
import com.cowork.channel.domain.meetingNote.repository.MeetingNoteRepository
import com.cowork.channel.domain.meetingNote.service.MeetingNoteAccessGuard
import com.cowork.channel.domain.meetingNote.service.support.MeetingNoteAttachmentSupport
import com.cowork.channel.domain.meetingNote.service.support.MeetingNoteContentSupport
import com.cowork.channel.domain.meetingNote.service.support.MeetingNoteLookupSupport
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import team.themoment.sdk.exception.ExpectedException
import tools.jackson.databind.json.JsonMapper
import java.util.Optional

class UpdateMeetingNoteServiceImplTest {

    private val meetingNoteRepository = mockk<MeetingNoteRepository>(relaxed = true)
    private val meetingNoteAccessGuard = mockk<MeetingNoteAccessGuard>(relaxed = true)
    private val meetingNoteLookupSupport = MeetingNoteLookupSupport(meetingNoteRepository)

    private val meetingNoteContentSupport = MeetingNoteContentSupport(JsonMapper.builder().build())

    private val attachmentPublisher = mockk<MeetingNoteAttachmentPublisher>(relaxed = true)

    private val service =
        UpdateMeetingNoteServiceImpl(
            meetingNoteAccessGuard,
            meetingNoteLookupSupport,
            meetingNoteContentSupport,
            MeetingNoteAttachmentSupport(),
            attachmentPublisher,
        )

    @Test
    fun `파일 첨부 권한 없이 기존 첨부를 유지하거나 제거할 수 있지만 새 파일은 추가할 수 없다`() {
        every { meetingNoteAccessGuard.requireAttachmentPermission(1L, 7L) } throws
            ExpectedException("권한이 없습니다.", HttpStatus.FORBIDDEN)
        val existing = note()
        val key = "chat-files/1/7/123e4567-e89b-12d3-a456-426614174000.pdf"
        existing.attachments.add(MeetingNoteAttachment(key, "자료.pdf"))
        every { meetingNoteRepository.findById(1L) } returns Optional.of(existing)

        service.updateNote(
            7L,
            1L,
            1L,
            UpdateMeetingNoteRequest(null, null, listOf(MeetingNoteAttachmentRequest(key, "자료.pdf"))),
        )
        service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(null, null, emptyList()))
        assertEquals(0, existing.attachments.size)

        val error = assertThrows(ExpectedException::class.java) {
            service.updateNote(
                7L,
                1L,
                1L,
                UpdateMeetingNoteRequest(null, null, listOf(MeetingNoteAttachmentRequest(key, "자료.pdf"))),
            )
        }
        assertEquals(HttpStatus.FORBIDDEN, error.statusCode)
        assertEquals(0, existing.attachments.size)
    }

    private fun note(
        id: Long = 1L,
        channelId: Long = 1L,
        templateId: Long = 10L,
        title: String = "주간 회의",
        content: String = "{}",
        createdBy: Long = 7L,
    ) = MeetingNote(
        id = id,
        channelId = channelId,
        templateId = templateId,
        title = title,
        content = content,
        createdBy = createdBy,
    )

    @Test
    fun `updateNote는 작성자이면 title과 content를 수정`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(1L, 7L) } returns Unit
        every { meetingNoteRepository.findById(1L) } returns Optional.of(note())

        val request = UpdateMeetingNoteRequest(title = "수정된 제목", content = "{\"key\":\"value\"}")
        val result = service.updateNote(7L, 1L, 1L, request)

        assertEquals("수정된 제목", result.title)
        assertEquals("{\"key\":\"value\"}", result.content)
    }

    @Test
    fun `updateNote는 null 필드는 수정하지 않음`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(1L, 7L) } returns Unit
        every { meetingNoteRepository.findById(1L) } returns Optional.of(note(title = "원래 제목"))

        val request = UpdateMeetingNoteRequest(title = null, content = "{\"updated\":true}")
        val result = service.updateNote(7L, 1L, 1L, request)

        assertEquals("원래 제목", result.title)
    }

    @Test
    fun `updateNote는 title이 공백이면 BAD_REQUEST`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(1L, 7L) } returns Unit

        val ex = assertThrows(ExpectedException::class.java) {
            service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(title = "   ", content = null))
        }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
    }

    @Test
    fun `updateNote는 title이 200자 초과이면 BAD_REQUEST`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(1L, 7L) } returns Unit

        val ex = assertThrows(ExpectedException::class.java) {
            service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(title = "a".repeat(201), content = null))
        }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
    }

    @Test
    fun `updateNote는 title을 코드 포인트 기준으로 센다`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(1L, 7L) } returns Unit
        every { meetingNoteRepository.findById(1L) } returns Optional.of(note())

        val result = service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(title = "😀".repeat(200), content = null))
        assertEquals("😀".repeat(200), result.title)

        val ex = assertThrows(ExpectedException::class.java) {
            service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(title = "😀".repeat(201), content = null))
        }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
    }

    @Test
    fun `updateNote는 content가 JSON 객체가 아니면 BAD_REQUEST`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(1L, 7L) } returns Unit

        listOf("not-json", "[\"a\"]", "\"text\"", "", "{\"a\":\"1\",\"a\":\"2\"}").forEach { content ->
            val ex = assertThrows(ExpectedException::class.java) {
                service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(title = null, content = content))
            }
            assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        }
    }

    @Test
    fun `updateNote는 변경 사항이 없으면 note를 그대로 반환`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(1L, 7L) } returns Unit
        every { meetingNoteRepository.findById(1L) } returns Optional.of(note(title = "주간 회의", content = "{}"))

        val request = UpdateMeetingNoteRequest(title = "주간 회의", content = "{}")
        val result = service.updateNote(7L, 1L, 1L, request)

        assertEquals("주간 회의", result.title)
        assertEquals("{}", result.content)
    }

    @Test
    fun `updateNote는 채널 읽기 권한이 없으면이면 FORBIDDEN`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(1L, 7L) } throws
            ExpectedException("채널 접근 권한이 없습니다.", HttpStatus.FORBIDDEN)

        val ex = assertThrows(ExpectedException::class.java) {
            service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(title = "x", content = null))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
    }

    @Test
    fun `updateNote는 작성자가 아니면 FORBIDDEN`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(1L, 99L) } returns Unit
        every { meetingNoteRepository.findById(1L) } returns Optional.of(note(createdBy = 7L))

        val ex = assertThrows(ExpectedException::class.java) {
            service.updateNote(99L, 1L, 1L, UpdateMeetingNoteRequest(title = "x", content = null))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
    }

    @Test
    fun `updateNote는 다른 채널의 회의록이면 NOT_FOUND`() {
        every { meetingNoteAccessGuard.requireChannelAccessForUpdate(2L, 7L) } returns Unit
        every { meetingNoteRepository.findById(1L) } returns Optional.of(note(channelId = 1L))

        val ex = assertThrows(ExpectedException::class.java) {
            service.updateNote(7L, 2L, 1L, UpdateMeetingNoteRequest(title = "x", content = null))
        }
        assertEquals(HttpStatus.NOT_FOUND, ex.statusCode)
    }

    @Test
    fun `첨부 목록 생략은 유지하고 빈 목록은 모두 해제한다`() {
        val existing = note()
        existing.attachments.add(
            MeetingNoteAttachment("chat-files/1/7/123e4567-e89b-12d3-a456-426614174000.pdf", "자료.pdf"),
        )
        every { meetingNoteRepository.findById(1L) } returns Optional.of(existing)

        service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(null, null))
        assertEquals(1, existing.attachments.size)

        service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(null, null, emptyList()))
        assertEquals(0, existing.attachments.size)
        verify { attachmentPublisher.publish(existing) }
    }

    @Test
    fun `본문 변경 없이 첨부파일만 교체하고 발행한다`() {
        val existing = note()
        every { meetingNoteRepository.findById(1L) } returns Optional.of(existing)
        val attachment =
            MeetingNoteAttachmentRequest("chat-files/1/7/123e4567-e89b-12d3-a456-426614174000.pdf", "자료.pdf")

        val result = service.updateNote(7L, 1L, 1L, UpdateMeetingNoteRequest(null, null, listOf(attachment)))

        assertEquals(attachment.objectKey, result.attachments.single().objectKey)
        verify { attachmentPublisher.publish(existing) }
    }
}
