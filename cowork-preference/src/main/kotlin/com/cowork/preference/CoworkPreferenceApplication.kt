package com.cowork.preference

import com.cowork.preference.domain.setting.event.TeamAgentPolicyAckConsumer
import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.domain.setting.service.agentPolicyConsumers
import com.cowork.preference.global.config.bindDeploymentEnvironment
import com.cowork.preference.global.config.registerSettingsCache
import io.vaxcer.core.container.VaxelDefinition
import io.vaxcer.data.kafka.KafkaSubscription
import io.vaxcer.runVaxcer
import org.apache.logging.slf4j.SLF4JServiceProvider
import org.slf4j.LoggerFactory.PROVIDER_PROPERTY_KEY

class CoworkPreferenceApplication

fun main() {
    // vaxcer also ships Logback. Select the provider for our ECS logs before the first logger loads. (Codex, 2026-12-12T21:05:00Z)
    System.getProperties().putIfAbsent(PROVIDER_PROPERTY_KEY, SLF4JServiceProvider::class.java.name)
    System.getProperties().putIfAbsent("slf4j.internal.verbosity", "WARN")
    runVaxcer<CoworkPreferenceApplication> {
        bindDeploymentEnvironment()
        vaxels {
            registerSettingsCache()
            agentPolicyConsumers.forEach { service ->
                register(
                    VaxelDefinition("${service}AgentPolicyAcknowledgment", KafkaSubscription::class) {
                        TeamAgentPolicyAckConsumer(service, get<TeamAgentPolicyAckRepository>())
                    },
                )
            }
        }
    }.awaitTermination()
}
