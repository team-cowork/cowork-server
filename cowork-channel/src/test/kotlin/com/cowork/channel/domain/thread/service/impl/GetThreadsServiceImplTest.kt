package com.cowork.channel.domain.thread.service.impl

import com.cowork.channel.domain.channel.entity.Channel
import com.cowork.channel.domain.channel.service.ChannelAccessGuard
import com.cowork.channel.domain.channel.service.TeamPermissionService
import com.cowork.channel.domain.thread.entity.Thread
import com.cowork.channel.domain.thread.entity.ThreadStatus
import com.cowork.channel.domain.thread.repository.ThreadRepository
import com.cowork.channel.global.policy.TeamAgentAccess
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.HttpStatus
import team.themoment.sdk.exception.ExpectedException

class GetThreadsServiceImplTest :
    DescribeSpec({
        lateinit var repository: ThreadRepository
        lateinit var teamAgentAccess: TeamAgentAccess
        lateinit var service: GetThreadsServiceImpl
        val pageable = PageRequest.of(1, 2, Sort.by(Sort.Direction.DESC, "createdAt", "id"))

        beforeEach {
            val channel = mockk<Channel> { every { teamId } returns 10L }
            val guard = mockk<ChannelAccessGuard> { every { findChannelOrThrow(3L) } returns channel }
            val permissions = mockk<TeamPermissionService>()
            every { permissions.requireChannelAccess(channel, 7L) } returns Unit
            repository = mockk()
            teamAgentAccess = mockk()
            service = GetThreadsServiceImpl(repository, guard, permissions, teamAgentAccess)
        }

        describe("GetThreadsServiceImpl 클래스의 getThreads 메서드는") {
            context("보관한 스레드를 포함하여 조회하면") {
                it("보관 상태와 정렬을 포함한 페이지 정보를 유지한다") {
                    val archived = Thread(
                        id = 4L,
                        channelId = 3L,
                        name = "회의",
                        parentMessageId = "message-1",
                        createdBy = 7L,
                        status = ThreadStatus.ACTIVE,
                        isArchived = true,
                    )
                    every { repository.findActiveByChannel(3L, true, pageable) } returns
                        PageImpl(listOf(archived), pageable, 3)

                    val result = service.getThreads(7L, 3L, true, pageable)

                    result.content.single().isArchived shouldBe true
                    result.totalElements shouldBe 3L
                    result.pageable shouldBe pageable
                }
            }

            context("팀에서 에이전트 접근을 차단하면") {
                it("스레드를 조회하기 전에 요청을 거부한다") {
                    every { teamAgentAccess.requireAllowed(10L) } throws
                        ExpectedException(TeamAgentAccess.DENIED_MESSAGE, HttpStatus.FORBIDDEN)

                    val error = shouldThrow<ExpectedException> {
                        service.getThreads(7L, 3L, false, pageable, isAgent = true)
                    }

                    error.statusCode shouldBe HttpStatus.FORBIDDEN
                    verify(exactly = 0) { repository.findActiveByChannel(any(), any(), any()) }
                }
            }
        }
    })
