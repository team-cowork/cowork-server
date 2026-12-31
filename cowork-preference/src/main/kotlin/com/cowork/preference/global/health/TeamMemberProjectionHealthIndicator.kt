package com.cowork.preference.global.health

import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import org.vaxcer.core.Component
import org.vaxcer.core.Qualifier
import org.vaxcer.core.health.Health
import org.vaxcer.core.health.HealthIndicator

@Component
class TeamMemberProjectionHealthIndicator(
    @Qualifier("teamReadiness") private val projectionReadiness: ProjectionReadinessView,
) : HealthIndicator {
    override val name: String = "teamMemberProjection"

    override suspend fun check(): Health {
        val snapshot = projectionReadiness.snapshot()
        val details = mapOf("reason" to snapshot.reason)
        return if (snapshot.ready) Health.up(details) else Health.down(details)
    }
}
