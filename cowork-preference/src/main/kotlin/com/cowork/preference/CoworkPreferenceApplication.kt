package com.cowork.preference

import com.cowork.preference.domain.setting.event.TeamAgentPolicyAckConsumer
import com.cowork.preference.domain.setting.repository.TeamAgentPolicyAckRepository
import com.cowork.preference.domain.setting.service.agentPolicyConsumers
import com.cowork.preference.global.config.bindDeploymentEnvironment
import com.cowork.preference.global.config.registerSettingsCache
import org.vaxcer.core.container.VaxelDefinition
import org.vaxcer.data.kafka.KafkaSubscription
import org.vaxcer.runVaxcer

class CoworkPreferenceApplication

fun main() {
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
