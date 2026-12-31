package com.cowork.channel.domain.channel.service.impl

import com.cowork.channel.domain.channel.entity.Channel
import com.cowork.channel.domain.channel.entity.ChannelType
import com.cowork.channel.domain.channel.entity.ChannelViewType
import com.cowork.channel.domain.channel.repository.ChannelRepository
import com.cowork.channel.domain.channel.service.TeamPermissionService
import com.cowork.channel.domain.channelRolePolicy.service.ChannelMessageReadPolicyEvaluator
import com.cowork.channel.global.policy.TeamAgentAccess
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify

class ListTeamChannelsServiceImplTest :
    DescribeSpec({
        lateinit var channelRepository: ChannelRepository
        lateinit var evaluator: ChannelMessageReadPolicyEvaluator
        lateinit var teamAgentAccess: TeamAgentAccess
        lateinit var service: ListTeamChannelsServiceImpl

        beforeEach {
            channelRepository = mockk()
            evaluator = mockk()
            teamAgentAccess = mockk()
            val teamPermissionService = mockk<TeamPermissionService>()
            every { teamPermissionService.requireTeamMember(10L, 42L) } returns Unit
            service = ListTeamChannelsServiceImpl(channelRepository, teamPermissionService, evaluator, teamAgentAccess)
        }

        describe("ListTeamChannelsServiceImpl 클래스의 execute 메서드는") {
            context("팀에서 에이전트 접근을 차단하면") {
                it("채널을 조회하지 않고 빈 목록을 반환한다") {
                    every { teamAgentAccess.isAllowed(10L) } returns false

                    val result = service.execute(42L, 10L, isAgent = true)

                    result.shouldBeEmpty()
                    verify(exactly = 0) { channelRepository.findActiveByTeam(any(), any()) }
                }
            }

            context("활성 채널 중 일부만 읽을 수 있으면") {
                it("읽을 수 있는 채널만 반환한다") {
                    val channel = Channel(
                        id = 1L,
                        teamId = 10L,
                        name = "일반",
                        type = ChannelType.TEXT,
                        viewType = ChannelViewType.TEXT,
                        description = null,
                        createdBy = 1L,
                    )
                    val channels = listOf(channel, mockk<Channel>())
                    every { channelRepository.findActiveByTeam(10L) } returns channels
                    every { evaluator.filterReadable(10L, 42L, channels) } returns listOf(channel)

                    val result = service.execute(42L, 10L)

                    result shouldBe listOf(channel)
                }
            }
        }
    })
