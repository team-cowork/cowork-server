package com.cowork.team.domain.teamMember

import com.cowork.team.domain.teamMember.projection.TeamSettingProjectionRepository
import com.cowork.team.global.projection.ProjectionReadinessGate
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.springframework.http.HttpStatus
import team.themoment.sdk.exception.ExpectedException

class TeamAgentAccessTest :
    DescribeSpec({
        describe("에이전트 팀 목록 정책은") {
            val projection = mockk<TeamSettingProjectionRepository>()
            val gate = mockk<ProjectionReadinessGate>()
            val policy = TeamAgentAccess(gate, projection)

            it("차단한 팀만 제외하고 순서를 유지하며 각 요청에서 정책을 조회한다") {
                every { gate.requireReady() } returns Unit
                every { projection.findAgentBlockedTeamIds(listOf(3L, 2L, 1L)) } returnsMany
                    listOf(setOf(2L), setOf(1L, 2L, 3L))

                policy.filterAccessible(listOf(3L, 2L, 1L)) shouldBe listOf(3L, 1L)
                policy.filterAccessible(listOf(3L, 2L, 1L)) shouldBe emptyList()
            }

            it("후보 팀이 없으면 설정을 조회하지 않는다") {
                policy.filterAccessible(emptyList()) shouldBe emptyList()

                verify(exactly = 0) { projection.findAgentBlockedTeamIds(emptyList()) }
            }

            it("설정이 동기화되지 않으면 기본값으로 허용하지 않는다") {
                every { gate.requireReady() } throws ExpectedException(HttpStatus.SERVICE_UNAVAILABLE)

                shouldThrow<ExpectedException> { policy.filterAccessible(listOf(1L)) }
                    .statusCode shouldBe HttpStatus.SERVICE_UNAVAILABLE
                verify(exactly = 0) { projection.findAgentBlockedTeamIds(listOf(1L)) }
            }
        }
    })
