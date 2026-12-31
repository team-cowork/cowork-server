package com.cowork.channel.domain.channelRolePolicy.service.impl

import com.cowork.channel.domain.channel.entity.Channel
import com.cowork.channel.domain.channel.entity.ChannelType
import com.cowork.channel.domain.channel.entity.ChannelViewType
import com.cowork.channel.domain.channel.repository.ChannelRepository
import com.cowork.channel.domain.channel.service.ChannelAccessGuard
import com.cowork.channel.domain.channel.service.TeamPermissionService
import com.cowork.channel.domain.channel.service.support.ChannelPermissionSupport
import com.cowork.channel.domain.channelRolePolicy.projection.ChannelRolePolicyProjectionRepository
import com.cowork.channel.domain.channelRolePolicy.repository.custom.ChannelRolePolicyRow
import com.cowork.channel.global.projection.ProjectionReadinessGate
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.springframework.http.HttpStatus
import team.themoment.sdk.exception.ExpectedException
import tools.jackson.databind.json.JsonMapper
import java.util.Optional

class QueryChannelRolePoliciesServiceImplTest :
    DescribeSpec({
        lateinit var teamPermissionService: TeamPermissionService
        lateinit var permissionSupport: ChannelPermissionSupport
        lateinit var policyRepository: ChannelRolePolicyProjectionRepository
        lateinit var service: QueryChannelRolePoliciesServiceImpl
        val channel = Channel(
            id = 3L,
            teamId = 10L,
            name = "일반",
            type = ChannelType.TEXT,
            viewType = ChannelViewType.TEXT,
            description = null,
            createdBy = 7L,
        )

        beforeEach {
            val channelRepository = mockk<ChannelRepository>()
            every { channelRepository.findById(3L) } returns Optional.of(channel)
            teamPermissionService = mockk(relaxed = true)
            permissionSupport = mockk(relaxed = true)
            policyRepository = mockk()
            service = QueryChannelRolePoliciesServiceImpl(
                ChannelAccessGuard(channelRepository),
                teamPermissionService,
                permissionSupport,
                policyRepository,
                mockk<ProjectionReadinessGate>(relaxed = true),
                JsonMapper.builder().build(),
            )
        }

        describe("QueryChannelRolePoliciesServiceImpl 클래스의 execute 메서드는") {
            context("팀 멤버에게 정책 조회 권한이 있으면") {
                it("조회 순서를 유지하고 각 역할의 권한을 변환한다") {
                    every { policyRepository.findActivePolicies(10L, 3L) } returns listOf(
                        ChannelRolePolicyRow(2L, 100, """{"message_read":true}"""),
                        ChannelRolePolicyRow(9L, 100, """{"message_send":true}"""),
                        ChannelRolePolicyRow(1L, 1, """{"message_read":false,"message_send":true}"""),
                    )

                    val result = service.execute(7L, 3L)

                    result.map { it.roleId } shouldBe listOf(2L, 9L, 1L)
                    result.map { it.priority } shouldBe listOf(100, 100, 1)
                    result.last().permissions shouldBe mapOf("message_read" to false, "message_send" to true)
                    verify { teamPermissionService.requireTeamMember(10L, 7L) }
                    verify { permissionSupport.requireRolePolicyAccess(channel, 7L) }
                }
            }

            context("채널 생성자가 팀을 탈퇴했으면") {
                it("역할 정책을 조회하기 전에 요청을 거부한다") {
                    every { teamPermissionService.requireTeamMember(10L, 7L) } throws
                        ExpectedException("팀 멤버만 접근할 수 있습니다.", HttpStatus.FORBIDDEN)

                    val error = shouldThrow<ExpectedException> { service.execute(7L, 3L) }

                    error.statusCode shouldBe HttpStatus.FORBIDDEN
                    verify(exactly = 0) { permissionSupport.requireRolePolicyAccess(any(), any()) }
                    verify(exactly = 0) { policyRepository.findActivePolicies(any(), any()) }
                }
            }
        }
    })
