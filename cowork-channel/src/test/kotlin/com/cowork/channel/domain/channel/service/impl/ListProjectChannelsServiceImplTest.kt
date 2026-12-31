package com.cowork.channel.domain.channel.service.impl

import com.cowork.channel.domain.channel.entity.Channel
import com.cowork.channel.domain.channel.entity.ChannelType
import com.cowork.channel.domain.channel.entity.ChannelViewType
import com.cowork.channel.domain.channel.repository.ChannelRepository
import com.cowork.channel.domain.channel.service.TeamPermissionService
import com.cowork.channel.domain.channelRolePolicy.service.ChannelMessageReadPolicyEvaluator
import com.cowork.channel.domain.project.entity.ProjectProjection
import com.cowork.channel.domain.project.repository.ProjectProjectionRepository
import com.cowork.channel.global.projection.ProjectionReadinessGate
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.springframework.http.HttpStatus
import team.themoment.sdk.exception.ExpectedException
import java.time.Instant
import java.util.Optional

class ListProjectChannelsServiceImplTest :
    DescribeSpec({
        lateinit var channelRepository: ChannelRepository
        lateinit var teamPermissionService: TeamPermissionService
        lateinit var projectProjectionRepository: ProjectProjectionRepository
        lateinit var evaluator: ChannelMessageReadPolicyEvaluator
        lateinit var service: ListProjectChannelsServiceImpl

        fun channel(id: Long) = Channel(
            id = id,
            teamId = 100L,
            projectId = 5L,
            name = "개발-$id",
            type = ChannelType.TEXT,
            viewType = ChannelViewType.TEXT,
            description = null,
            createdBy = 1L,
        )

        beforeEach {
            channelRepository = mockk()
            teamPermissionService = mockk()
            projectProjectionRepository = mockk()
            evaluator = mockk()
            val projectionReadinessGate = mockk<ProjectionReadinessGate>(relaxed = true)
            service = ListProjectChannelsServiceImpl(
                channelRepository,
                teamPermissionService,
                projectProjectionRepository,
                projectionReadinessGate,
                evaluator,
            )
            every { projectProjectionRepository.findById(5L) } returns
                Optional.of(ProjectProjection(5L, 100L, sourceOccurredAt = Instant.EPOCH))
            every { teamPermissionService.requireTeamMember(100L, 1L) } returns Unit
        }

        describe("ListProjectChannelsServiceImpl 클래스의 execute 메서드는") {
            context("팀 멤버가 프로젝트 채널 중 일부만 읽을 수 있으면") {
                it("프로젝트가 속한 팀에서 읽을 수 있는 채널만 반환한다") {
                    val hidden = channel(1L)
                    val readable = channel(2L)
                    val channels = listOf(hidden, readable)
                    every { channelRepository.findActiveByProject(100L, 5L) } returns channels
                    every { evaluator.filterReadable(100L, 1L, channels) } returns listOf(readable)

                    val result = service.execute(1L, 5L)

                    result.map { it.id } shouldBe listOf(readable.id)
                    verify { teamPermissionService.requireTeamMember(100L, 1L) }
                }
            }

            context("요청자가 팀 멤버가 아니면") {
                it("채널을 조회하기 전에 요청을 거부한다") {
                    every { teamPermissionService.requireTeamMember(100L, 1L) } throws
                        ExpectedException("팀 멤버만 접근할 수 있습니다.", HttpStatus.FORBIDDEN)

                    val error = shouldThrow<ExpectedException> { service.execute(1L, 5L) }

                    error.statusCode shouldBe HttpStatus.FORBIDDEN
                    verify(exactly = 0) { channelRepository.findActiveByProject(any(), any()) }
                }
            }

            context("프로젝트에 활성 채널이 없으면") {
                it("빈 목록을 반환한다") {
                    every { channelRepository.findActiveByProject(100L, 5L) } returns emptyList()
                    every { evaluator.filterReadable(100L, 1L, emptyList()) } returns emptyList()

                    val result = service.execute(1L, 5L)

                    result.shouldBeEmpty()
                    verify { teamPermissionService.requireTeamMember(100L, 1L) }
                }
            }

            context("프로젝트 정보가 동기화되지 않았으면") {
                it("팀 권한을 확인하기 전에 동기화 오류를 반환한다") {
                    every { projectProjectionRepository.findById(5L) } returns Optional.empty()

                    val error = shouldThrow<ExpectedException> { service.execute(1L, 5L) }

                    error.statusCode shouldBe HttpStatus.SERVICE_UNAVAILABLE
                    verify(exactly = 0) { teamPermissionService.requireTeamMember(any(), any()) }
                }
            }
        }
    })
