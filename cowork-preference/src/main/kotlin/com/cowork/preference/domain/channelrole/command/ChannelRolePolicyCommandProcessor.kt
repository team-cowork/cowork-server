package com.cowork.preference.domain.channelrole.command

import com.cowork.preference.domain.access.permission.PermissionKeys
import com.cowork.preference.domain.access.permission.RolePolicy
import com.cowork.preference.domain.access.projection.channel.entity.ChannelLifecycleProjection
import com.cowork.preference.domain.access.projection.channel.repository.ChannelLifecycleProjectionRepository
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection
import com.cowork.preference.domain.access.projection.team.repository.TeamMemberProjectionRepository
import com.cowork.preference.domain.access.repository.InitialResourceAccessRepository
import com.cowork.preference.domain.channelrole.command.entity.ProcessedChannelRolePolicyCommand
import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommand
import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommandEnvelope
import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommandType
import com.cowork.preference.domain.channelrole.command.repository.ChannelRolePolicyCommandInboxRepository
import com.cowork.preference.domain.channelrole.event.ChannelRolePolicyEvents
import com.cowork.preference.domain.channelrole.exception.ChannelRolePolicyProjectionNotReadyException
import com.cowork.preference.domain.channelrole.model.ChannelRolePolicyPermissions
import com.cowork.preference.domain.channelrole.model.ChannelRolePolicyState
import com.cowork.preference.domain.channelrole.repository.ChannelAccessStateRepository
import com.cowork.preference.domain.channelrole.repository.ChannelRolePolicyRepository
import com.cowork.preference.domain.teamrole.model.TeamRoleDefinition
import com.cowork.preference.domain.teamrole.repository.TeamRoleAssignmentRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.messaging.command.model.CommandQuarantineRecord
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.vaxcer.core.Component
import org.vaxcer.core.Qualifier
import java.time.Instant
import java.time.temporal.ChronoUnit

@Component
class ChannelRolePolicyCommandProcessor(
    private val channelRolePolicyRepository: ChannelRolePolicyRepository,
    private val teamRoleRepository: TeamRoleRepository,
    private val teamRoleAssignmentRepository: TeamRoleAssignmentRepository,
    private val teamMemberProjectionRepository: TeamMemberProjectionRepository,
    private val channelLifecycleProjectionRepository: ChannelLifecycleProjectionRepository,
    private val channelRolePolicyCommandInboxRepository: ChannelRolePolicyCommandInboxRepository,
    private val preferenceTransactionManager: PreferenceTransactionManager,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
    @Qualifier("channelRolePolicyReadiness") private val readiness: ProjectionReadinessView,
    private val initialResourceAccessRepository: InitialResourceAccessRepository,
    private val channelAccessStateRepository: ChannelAccessStateRepository,
) {
    suspend fun process(rawCommand: ChannelRolePolicyCommand) {
        val command = rawCommand.canonicalized()
        preferenceTransactionManager.write {
            val matches = channelRolePolicyCommandInboxRepository.findMatches(command)
            matches.byOperationId?.let { existing ->
                if (existing.matches(command)) {
                    replay(command.operationId, existing.result)
                } else {
                    enqueueFailure(
                        command.envelope(),
                        "OPERATION_ID_REUSED",
                        "operationId was already used for a different request",
                    )
                }
                return@write
            }
            matches.byIdempotencyKey?.let { existing ->
                if (existing.matches(command)) {
                    replay(command.operationId, existing.result)
                } else {
                    enqueueFailure(
                        command.envelope(),
                        "IDEMPOTENCY_KEY_REUSED",
                        "Idempotency-Key was already used for a different request",
                    )
                }
                return@write
            }
            if (!readiness.isReady) {
                throw ChannelRolePolicyProjectionNotReadyException(
                    "team.member.event or channel.event.v2 projection is not ready",
                )
            }

            val outcome = try {
                applyCommand(command)
            } catch (rejected: CommandRejected) {
                rejected(command.envelope(), rejected.code, rejected.message)
            }
            preferenceOutboxRepository.enqueueAll(outcome.stateEvents)
            preferenceOutboxRepository.enqueue(
                ChannelRolePolicyEvents.channelRolePolicyCommandResult(
                    command.operationId,
                    outcome.result,
                    outcome.occurredAt,
                ),
            )
            channelRolePolicyCommandInboxRepository.insert(command, outcome.result)
        }
    }

    suspend fun rejectInvalid(
        envelope: ChannelRolePolicyCommandEnvelope,
        quarantineRecord: CommandQuarantineRecord,
        reason: String,
    ) {
        preferenceTransactionManager.write {
            if (!channelRolePolicyCommandInboxRepository.quarantine(quarantineRecord)) return@write
            val outcome = rejected(envelope, "INVALID_COMMAND", normalizedErrorMessage(reason))
            preferenceOutboxRepository.enqueue(
                ChannelRolePolicyEvents.channelRolePolicyCommandResult(
                    envelope.operationId,
                    outcome.result,
                    outcome.occurredAt,
                ),
            )
        }
    }

    private suspend fun applyCommand(command: ChannelRolePolicyCommand): CommandOutcome {
        val channel = requireActiveChannel(command)
        if (teamRoleRepository.isTeamDeleted(command.teamId)) {
            reject("TEAM_DELETED", "삭제된 팀의 채널 역할 정책은 변경할 수 없습니다.")
        }
        val actor = requireActiveActor(command)
        val role = teamRoleRepository.findRole(command.teamId, command.roleId)
            ?: reject("ROLE_NOT_FOUND", "같은 팀에 속한 역할을 찾을 수 없습니다.")
        requirePolicyManager(command, channel, actor, role)

        val state = when (command.commandType) {
            ChannelRolePolicyCommandType.UPSERT -> channelRolePolicyRepository.upsertPolicy(
                teamId = command.teamId,
                channelId = command.channelId,
                roleId = command.roleId,
                permissions = requireNotNull(command.permissions),
            )

            ChannelRolePolicyCommandType.DELETE -> channelRolePolicyRepository.deletePolicy(
                teamId = command.teamId,
                channelId = command.channelId,
                roleId = command.roleId,
            )
        }
        initialResourceAccessRepository.claim("CHANNEL", command.channelId)
        channelAccessStateRepository.refreshChannel(command.channelId)
        return success(command, state)
    }

    /**
     * 채널 projection row를 잠가 기존 거부 검증과 정책 교체, 삭제 정리의 순서를 직렬화한다.
     * 삭제가 먼저 반영됐으면 command를 종료하고, 정책이 먼저 반영됐으면 뒤따른 삭제가 그 정책을 정리한다.
     */
    private suspend fun requireActiveChannel(command: ChannelRolePolicyCommand): ChannelLifecycleProjection {
        val channel = channelLifecycleProjectionRepository.findForUpdate(command.channelId)
            ?: throw ChannelRolePolicyProjectionNotReadyException(
                "channel projection is missing for ${command.channelId}",
            )
        if (channel.deleted) reject("CHANNEL_DELETED", "삭제된 채널의 역할 정책은 변경할 수 없습니다.")
        if (channel.teamId != command.teamId) {
            reject("CHANNEL_TEAM_MISMATCH", "요청한 팀에 속한 채널을 찾을 수 없습니다.")
        }
        return channel
    }

    private suspend fun requireActiveActor(command: ChannelRolePolicyCommand): TeamMemberProjection {
        val member = teamMemberProjectionRepository.findByTeamIdAndAccountIdForShare(command.teamId, command.actorId)
            ?: throw ChannelRolePolicyProjectionNotReadyException(
                "member projection is missing for ${command.teamId}:${command.actorId}",
            )
        if (member.sourceOccurredAt.isBefore(command.actorMembershipVersion)) {
            throw ChannelRolePolicyProjectionNotReadyException(
                "member projection is behind command version for ${command.teamId}:${command.actorId}",
            )
        }
        if (member.sourceOccurredAt.isAfter(command.actorMembershipVersion)) {
            reject("ACTOR_MEMBERSHIP_CHANGED", "요청 이후 팀 멤버십 상태가 변경되었습니다.")
        }
        if (member.deleted) reject("ACTOR_NOT_MEMBER", "해당 팀 멤버를 찾을 수 없습니다.")
        return member
    }

    private suspend fun requirePolicyManager(
        command: ChannelRolePolicyCommand,
        channel: ChannelLifecycleProjection,
        actor: TeamMemberProjection,
        target: TeamRoleDefinition,
    ) {
        val assigned = teamRoleAssignmentRepository.findMemberRoles(command.teamId)
            .filter { it.accountId == command.actorId }.map { it.roleId }.toSet()
        val roles = teamRoleRepository.findRoles(command.teamId).filter {
            it.isDefault || it.id in assigned
        }
        if (roles.any { RolePolicy.allows(it.permissions, "administrator") }) return
        if (roles.none { RolePolicy.allows(it.permissions, PermissionKeys.MANAGE_ROLES) }) {
            reject("FORBIDDEN", "역할 관리 권한이 없습니다.")
        }
        val highestCustomPriority = roles.filterNot { it.isDefault }.maxOfOrNull { it.priority }
            ?: reject("FORBIDDEN", "사용자 정의 역할 관리 권한이 없습니다.")
        if (!target.isDefault && target.priority >= highestCustomPriority) {
            reject("FORBIDDEN", "자신의 최상위 역할보다 높거나 같은 역할은 관리할 수 없습니다.")
        }
        val accessPermission = when (channel.channelType) {
            "TEXT" -> PermissionKeys.MESSAGE_READ
            "VOICE" -> PermissionKeys.VOICE_CONNECT
            else -> reject("FORBIDDEN", "채널에 접근할 권한이 없습니다.")
        }
        if (!channelRolePolicyRepository.canAccess(
                command.teamId,
                command.actorId,
                command.channelId,
                accessPermission,
                channel.isPrivate,
            )
        ) {
            reject("FORBIDDEN", "채널에 접근할 권한이 없습니다.")
        }
        val currentOverwrite = channelRolePolicyRepository.findPolicy(
            command.teamId,
            command.channelId,
            command.roleId,
        )?.permissions
        val grants = PermissionKeys.CHANNEL_SCOPED.filter { permission ->
            command.permissions?.get(permission).booleanOrNull()
                ?: (
                    currentOverwrite?.get(permission).booleanOrNull() == false ||
                        (command.permissions == null && target.permissions[permission] == true)
                    )
        }
        for (permission in grants) {
            if (!channelRolePolicyRepository.canAccess(
                    command.teamId,
                    command.actorId,
                    command.channelId,
                    permission,
                    channel.isPrivate,
                )
            ) {
                reject("FORBIDDEN", "자신이 보유하지 않은 권한은 부여할 수 없습니다.")
            }
        }
    }

    private fun success(command: ChannelRolePolicyCommand, state: ChannelRolePolicyState): CommandOutcome {
        val permissions = state.permissions?.let(ChannelRolePolicyPermissions::canonicalize)
        val stateEvent = ChannelRolePolicyEvents.channelRolePolicyState(
            teamId = state.teamId,
            channelId = state.channelId,
            roleId = state.roleId,
            permissions = permissions,
            occurredAt = state.stateOccurredAt,
            snapshot = false,
        )
        val occurredAt = now()
        val result = commandResult(command.envelope(), "SUCCEEDED", occurredAt) {
            put("permissions", permissions ?: JsonNull)
            put("error", JsonNull)
            putJsonObject("projection") {
                put("key", stateEvent.key)
                put("occurredAt", state.stateOccurredAt.toString())
                put("deleted", permissions == null)
            }
        }
        return CommandOutcome(listOf(stateEvent), result, occurredAt)
    }

    private fun rejected(envelope: ChannelRolePolicyCommandEnvelope, code: String, message: String): CommandOutcome {
        val occurredAt = now()
        val result = commandResult(envelope, "FAILED", occurredAt) {
            put("permissions", JsonNull)
            put("projection", JsonNull)
            putJsonObject("error") {
                put("code", code)
                put("message", normalizedErrorMessage(message))
            }
        }
        return CommandOutcome(emptyList(), result, occurredAt)
    }

    private suspend fun replay(operationId: String, storedResult: JsonObject) {
        val result = JsonObject(storedResult + ("operationId" to JsonPrimitive(operationId)))
        val occurredAt = Instant.parse(result["occurredAt"].stringOrNull())
        preferenceOutboxRepository.enqueue(
            ChannelRolePolicyEvents.channelRolePolicyCommandResult(operationId, result, occurredAt),
        )
    }

    private suspend fun enqueueFailure(envelope: ChannelRolePolicyCommandEnvelope, code: String, message: String) {
        val outcome = rejected(envelope, code, message)
        preferenceOutboxRepository.enqueue(
            ChannelRolePolicyEvents.channelRolePolicyCommandResult(
                envelope.operationId,
                outcome.result,
                outcome.occurredAt,
            ),
        )
    }

    private fun commandResult(
        envelope: ChannelRolePolicyCommandEnvelope,
        status: String,
        occurredAt: Instant,
        details: JsonObjectBuilder.() -> Unit,
    ): JsonObject = buildJsonObject {
        put("schemaVersion", ChannelRolePolicyCommandContract.SCHEMA_VERSION)
        put("operationId", envelope.operationId)
        put("idempotencyKey", envelope.idempotencyKey)
        put("requestHash", envelope.requestHash)
        put("commandType", envelope.commandType.name)
        put("teamId", envelope.teamId)
        put("channelId", envelope.channelId)
        put("roleId", envelope.roleId)
        put("status", status)
        put("occurredAt", occurredAt.toString())
        details()
    }

    private fun ProcessedChannelRolePolicyCommand.matches(command: ChannelRolePolicyCommand): Boolean =
        actorId == command.actorId &&
            idempotencyKey == command.idempotencyKey &&
            requestHash == command.requestHash &&
            commandType == command.commandType &&
            teamId == command.teamId &&
            channelId == command.channelId &&
            roleId == command.roleId &&
            Instant.parse(actorMembershipVersion) == command.actorMembershipVersion &&
            permissions == command.permissions

    private fun ChannelRolePolicyCommand.envelope(): ChannelRolePolicyCommandEnvelope =
        ChannelRolePolicyCommandEnvelope(
            operationId = operationId,
            idempotencyKey = idempotencyKey,
            requestHash = requestHash,
            commandType = commandType,
            teamId = teamId,
            channelId = channelId,
            roleId = roleId,
        )

    private fun ChannelRolePolicyCommand.canonicalized(): ChannelRolePolicyCommand = when (commandType) {
        ChannelRolePolicyCommandType.UPSERT -> copy(
            permissions = ChannelRolePolicyPermissions.canonicalize(requireNotNull(permissions)),
        )

        ChannelRolePolicyCommandType.DELETE -> copy(permissions = null)
    }

    private fun now(): Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)

    private fun normalizedErrorMessage(message: String): String =
        message.ifBlank { "invalid command" }.take(MAX_ERROR_MESSAGE_LENGTH)

    private fun reject(code: String, message: String): Nothing = throw CommandRejected(code, message)

    private data class CommandOutcome(
        val stateEvents: List<PreferenceEvent>,
        val result: JsonObject,
        val occurredAt: Instant,
    )

    private class CommandRejected(val code: String, override val message: String) : RuntimeException(message)

    private companion object {
        const val MAX_ERROR_MESSAGE_LENGTH = 1_000
    }
}
