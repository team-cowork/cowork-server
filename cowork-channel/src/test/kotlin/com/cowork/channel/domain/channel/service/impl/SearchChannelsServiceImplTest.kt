package com.cowork.channel.domain.channel.service.impl

import com.cowork.channel.domain.channel.entity.Channel
import com.cowork.channel.domain.channel.entity.ChannelType
import com.cowork.channel.domain.channel.entity.ChannelViewType
import com.cowork.channel.domain.channel.repository.ChannelRepository
import com.cowork.channel.domain.channel.service.TeamPermissionService
import com.cowork.channel.domain.channelRolePolicy.service.ChannelMessageReadPolicyEvaluator
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.springframework.http.HttpStatus
import team.themoment.sdk.exception.ExpectedException

class SearchChannelsServiceImplTest :
    DescribeSpec({
        lateinit var channelRepository: ChannelRepository
        lateinit var teamPermissionService: TeamPermissionService
        lateinit var evaluator: ChannelMessageReadPolicyEvaluator
        lateinit var service: SearchChannelsServiceImpl

        fun channel(id: Long, isPrivate: Boolean) = Channel(
            id = id,
            teamId = 10L,
            name = "secret",
            type = ChannelType.TEXT,
            viewType = ChannelViewType.TEXT,
            description = null,
            isPrivate = isPrivate,
            createdBy = 1L,
        )

        beforeEach {
            channelRepository = mockk()
            teamPermissionService = mockk()
            evaluator = mockk()
            every { teamPermissionService.requireTeamMember(10L, 42L) } returns Unit
            service = SearchChannelsServiceImpl(channelRepository, teamPermissionService, evaluator)
        }

        describe("SearchChannelsServiceImpl 클래스의 execute 메서드는") {
            context("검색 결과에 읽을 수 없는 비공개 채널이 있으면") {
                it("읽을 수 있는 공개 채널과 비공개 채널만 반환한다") {
                    val channels = listOf(channel(1L, false), channel(2L, true), channel(3L, true))
                    every { channelRepository.findActiveByTeam(10L, "secret") } returns channels
                    every { evaluator.filterReadable(10L, 42L, channels) } returns channels.take(2)

                    val result = service.execute(42L, 10L, "secret")

                    result.map { it.id } shouldBe listOf(1L, 2L)
                }
            }

            context("검색어가 공백뿐이면") {
                it("팀 채널 전체를 조회하지 않고 빈 목록을 반환한다") {
                    val result = service.execute(42L, 10L, "   ")

                    result.shouldBeEmpty()
                    verify(exactly = 0) { channelRepository.findActiveByTeam(any(), any()) }
                }
            }

            context("요청자가 팀 멤버가 아니면") {
                it("채널을 검색하기 전에 요청을 거부한다") {
                    every { teamPermissionService.requireTeamMember(10L, 99L) } throws
                        ExpectedException("팀 멤버만 접근할 수 있습니다.", HttpStatus.FORBIDDEN)

                    val error = shouldThrow<ExpectedException> { service.execute(99L, 10L, "secret") }

                    error.statusCode shouldBe HttpStatus.FORBIDDEN
                    verify(exactly = 0) { channelRepository.findActiveByTeam(any(), any()) }
                }
            }
        }
    })
