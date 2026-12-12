package com.cowork.preference.domain.setting.repository

import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import java.time.Instant
import java.util.UUID

internal interface TeamAgentPolicyAckRepository {
    suspend fun confirmAttempt(teamId: Long, attemptId: UUID, version: Instant): Boolean

    suspend fun recordChat(teamId: Long, attemptId: UUID, version: Instant, generation: UUID)

    suspend fun retireChatGeneration(generation: UUID)

    suspend fun record(consumerService: String, teamId: Long, attemptId: UUID, version: Instant)

    suspend fun clearExpired()

    suspend fun quarantine(record: CommandQuarantineRecord)
}
