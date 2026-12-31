package com.cowork.preference.domain.channelrole.command

import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommand
import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommandEnvelope
import com.cowork.preference.domain.channelrole.command.repository.ChannelRolePolicyCommandInboxRepository
import com.cowork.preference.global.messaging.command.CommandConsumer
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.event.PreferenceTopics
import org.vaxcer.core.Component
import org.vaxcer.core.Value

@Component
class ChannelRolePolicyCommandConsumer(
    @Value("\${kafka.group.id.channel.role.policy.command:}") groupId: String,
    private val processor: ChannelRolePolicyCommandProcessor,
    private val inboxRepository: ChannelRolePolicyCommandInboxRepository,
) : CommandConsumer<ChannelRolePolicyCommand, ChannelRolePolicyCommandEnvelope>(
    groupId.ifBlank { "cowork-preference-channel-role-policy-command" },
    PreferenceTopics.CHANNEL_ROLE_POLICY_COMMAND_TOPIC,
    "channel role policy command",
) {
    override fun parse(key: String?, value: String?) = ChannelRolePolicyCommandParser.parse(key, value)

    override suspend fun applyCommand(command: ChannelRolePolicyCommand) = processor.process(command)

    override suspend fun rejectInvalid(
        envelope: ChannelRolePolicyCommandEnvelope,
        record: CommandQuarantineRecord,
        reason: String,
    ) = processor.rejectInvalid(envelope, record, reason)

    override suspend fun quarantine(record: CommandQuarantineRecord) {
        inboxRepository.quarantine(record)
    }
}
