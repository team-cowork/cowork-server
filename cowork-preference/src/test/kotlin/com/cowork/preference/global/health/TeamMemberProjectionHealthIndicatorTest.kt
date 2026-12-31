package com.cowork.preference.global.health

import com.cowork.preference.global.projection.readiness.ProjectionReadinessSnapshot
import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.vaxcer.core.health.HealthStatus

class TeamMemberProjectionHealthIndicatorTest :
    FunSpec({
        test("팀 멤버 프로젝션이 중단되면 준비 상태와 원인을 헬스체크에 반영한다") {
            val readiness = mockk<ProjectionReadinessView>()
            val indicator = TeamMemberProjectionHealthIndicator(readiness)
            every { readiness.snapshot() } returns ProjectionReadinessSnapshot(true, "caught up", true)
            indicator.check().status shouldBe HealthStatus.UP

            every { readiness.snapshot() } returns ProjectionReadinessSnapshot(false, "subscription stopped", true)
            val health = indicator.check()
            health.status shouldBe HealthStatus.DOWN
            health.details["reason"] shouldBe "subscription stopped"
        }
    })
