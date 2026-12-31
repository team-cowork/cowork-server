package com.cowork.preference.global.config

import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.domain.setting.service.TeamAgentPolicyConfirmation
import com.cowork.preference.domain.webhook.security.WebhookSecrets
import com.cowork.preference.domain.webhook.security.WebhookUrlSigner
import com.cowork.preference.global.projection.readiness.CombinedProjectionReadiness
import com.cowork.preference.global.projection.readiness.ProjectionReadiness
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.prometheus.metrics.model.registry.PrometheusRegistry
import org.vaxcer.core.Configuration
import org.vaxcer.core.Qualifier
import org.vaxcer.core.Value
import org.vaxcer.core.Vaxel
import java.time.Clock
import io.micrometer.core.instrument.Clock as MicrometerClock

@Configuration
class PreferenceConfiguration {
    @Vaxel
    fun preferenceMeterRegistry(prometheusRegistry: PrometheusRegistry) =
        PrometheusMeterRegistry(PrometheusConfig.DEFAULT, prometheusRegistry, MicrometerClock.SYSTEM)

    @Vaxel
    fun teamReadiness() = ProjectionReadiness()

    @Vaxel
    fun channelReadiness() = ProjectionReadiness()

    @Vaxel
    fun projectReadiness() = ProjectionReadiness()

    @Vaxel
    fun dmReadiness() = ProjectionReadiness()

    @Vaxel
    fun channelRolePolicyReadiness(
        @Qualifier("teamReadiness") team: ProjectionReadiness,
        @Qualifier("channelReadiness") channel: ProjectionReadiness,
    ) = CombinedProjectionReadiness(listOf(team, channel))

    @Vaxel
    fun projectAccessReadiness(
        @Qualifier("teamReadiness") team: ProjectionReadiness,
        @Qualifier("projectReadiness") project: ProjectionReadiness,
    ) = CombinedProjectionReadiness(listOf(team, project))

    @Vaxel
    fun channelAccessReadiness(
        @Qualifier("teamReadiness") team: ProjectionReadiness,
        @Qualifier("channelReadiness") channel: ProjectionReadiness,
        @Qualifier("dmReadiness") dm: ProjectionReadiness,
    ) = CombinedProjectionReadiness(listOf(team, channel, dm))

    @Vaxel
    internal fun teamAgentPolicyConfirmation(repository: TeamAgentPolicyAckRepository) =
        TeamAgentPolicyConfirmation(repository::confirmAttempt)

    @Vaxel
    fun webhookSecrets(@Value("\${webhook.secret.encryption.key:}") encodedKey: String) = WebhookSecrets(encodedKey)

    @Vaxel
    fun webhookUrlSigner(@Value("\${webhook.url.signing.key:}") encodedKey: String) = WebhookUrlSigner(encodedKey)

    @Vaxel
    fun clock(): Clock = Clock.systemUTC()
}
