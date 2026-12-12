package com.cowork.preference.domain.channelrole.command

import com.cowork.preference.domain.access.projection.channel.entity.ChannelLifecycleProjection
import com.cowork.preference.domain.access.projection.channel.repository.ChannelLifecycleProjectionRepository
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection
import com.cowork.preference.domain.access.projection.team.repository.TeamMemberProjectionRepository
import com.cowork.preference.domain.access.repository.InitialResourceAccessRepository
import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommand
import com.cowork.preference.domain.channelrole.command.model.ChannelRolePolicyCommandType
import com.cowork.preference.domain.channelrole.command.repository.ChannelRolePolicyCommandInboxRepository
import com.cowork.preference.domain.channelrole.exception.ChannelRolePolicyProjectionNotReadyException
import com.cowork.preference.domain.channelrole.model.ChannelRolePolicyState
import com.cowork.preference.domain.channelrole.repository.ChannelRolePolicyRepository
import com.cowork.preference.domain.teamrole.model.AccountTeamRole
import com.cowork.preference.domain.teamrole.model.TeamRoleDefinition
import com.cowork.preference.domain.teamrole.repository.TeamRoleAssignmentRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.jsonMapper
import com.cowork.preference.global.messaging.command.model.ProcessedCommandMatches
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.time.OffsetDateTime

class ChannelRolePolicyCommandProcessorTest {

    private lateinit var fixture: Fixture

    @BeforeEach
    fun setUp() {
        fixture = Fixture()
    }

    @Nested
    inner class Process {

        @Test
        fun `요청자가 활성 멤버이고 역할도 같은 팀에 있으면 정책을 변경한다`() = runBlocking {
            fixture.stubActiveCommand()
            coEvery {
                fixture.policyRepository.upsertPolicy(
                    command.teamId,
                    command.channelId,
                    command.roleId,
                    requireNotNull(command.permissions),
                )
            } returns ChannelRolePolicyState(
                command.teamId,
                command.channelId,
                command.roleId,
                command.permissions,
                Instant.parse("2026-08-30T01:02:05Z"),
            )

            fixture.processor.process(command)

            coVerify(exactly = 1) {
                fixture.policyRepository.upsertPolicy(
                    command.teamId,
                    command.channelId,
                    command.roleId,
                    requireNotNull(command.permissions),
                )
            }
        }

        @Test
        fun `명령 처리 전에 역할 관리 권한이 회수되면 정책 변경을 거부한다`() = runBlocking {
            val result = slot<ObjectNode>()
            fixture.stubActiveCommand(actorRole = "MEMBER")
            coEvery { fixture.assignmentRepository.findMemberRoles(command.teamId) } returns emptyList()
            coEvery { fixture.roleRepository.findRoles(command.teamId) } returns emptyList()
            coEvery { fixture.inboxRepository.insert(command, capture(result)) } returns Unit
            fixture.processor.process(command)
            assertEquals("FORBIDDEN", result.captured.at("/error/code").stringValue())
            coVerify(exactly = 0) { fixture.policyRepository.upsertPolicy(any(), any(), any(), any()) }
            coVerify(exactly = 0) { fixture.initialAccess.claim(any(), any()) }
        }

        @Test
        fun `역할 관리자가 자신의 현재 채널 권한에 없는 허용을 추가할 수 없다`() = runBlocking {
            val grantCommand = command.copy(permissions = jsonMapper.createObjectNode().put("message_send", true))
            val result = slot<ObjectNode>()
            fixture.stubActiveCommand(
                command = grantCommand,
                actorRole = "MEMBER",
                channel = activeChannel,
            )
            coEvery { fixture.assignmentRepository.findMemberRoles(command.teamId) } returns
                listOf(AccountTeamRole(command.actorId, command.teamId, 20L))
            coEvery { fixture.roleRepository.findRoles(command.teamId) } returns
                listOf(sameTeamRole.copy(id = 20L, priority = 100, permissions = mapOf("manage_roles" to true)))
            coEvery {
                fixture.policyRepository.canAccess(
                    command.teamId,
                    command.actorId,
                    command.channelId,
                    "message_read",
                    false,
                )
            } returns true
            coEvery { fixture.inboxRepository.insert(grantCommand, capture(result)) } returns Unit
            fixture.processor.process(grantCommand)
            assertEquals("FORBIDDEN", result.captured.at("/error/code").stringValue())
            coVerify(exactly = 0) { fixture.policyRepository.upsertPolicy(any(), any(), any(), any()) }
        }

        @Test
        fun `거부만 추가할 때 변경하지 않는 대상 역할의 기본 허용은 요구하지 않는다`() = runBlocking {
            val denyCommand = command.copy(permissions = jsonMapper.createObjectNode().put("message_send", false))
            fixture.stubPolicyManagerCommand(
                denyCommand,
                sameTeamRole.copy(permissions = mapOf("message_manage" to true)),
            )
            val result = slot<ObjectNode>()
            coEvery { fixture.inboxRepository.insert(denyCommand, capture(result)) } returns Unit

            fixture.processor.process(denyCommand)

            assertEquals("SUCCEEDED", result.captured.get("status")?.stringValue(null))
        }

        @Test
        fun `기존 거부를 유지하는 요청은 미보유 권한도 거부 상태로 저장할 수 있다`() = runBlocking {
            val denyCommand = command.copy(
                permissions = jsonMapper.createObjectNode().put("message_send", false).put("message_manage", false),
            )
            fixture.stubPolicyManagerCommand(
                denyCommand,
                sameTeamRole.copy(permissions = mapOf("message_manage" to true)),
                jsonMapper.createObjectNode().put("message_manage", false),
            )
            val result = slot<ObjectNode>()
            coEvery { fixture.inboxRepository.insert(denyCommand, capture(result)) } returns Unit

            fixture.processor.process(denyCommand)

            assertEquals("SUCCEEDED", result.captured.get("status")?.stringValue(null))
        }

        @Test
        fun `기존 거부 키를 누락하여 다른 역할의 미보유 권한을 복원할 수 없다`() = runBlocking {
            val denyCommand = command.copy(permissions = jsonMapper.createObjectNode().put("message_send", false))
            fixture.stubPolicyManagerCommand(
                denyCommand,
                existingPermissions = jsonMapper.createObjectNode().put("message_manage", false),
            )
            val result = slot<ObjectNode>()
            coEvery { fixture.inboxRepository.insert(denyCommand, capture(result)) } returns Unit

            fixture.processor.process(denyCommand)

            assertEquals("FORBIDDEN", result.captured.at("/error/code").stringValue())
            coVerify(exactly = 0) { fixture.policyRepository.upsertPolicy(any(), any(), any(), any()) }
        }

        @Test
        fun `정책 삭제로 다른 역할의 미보유 권한에 대한 거부를 해제할 수 없다`() = runBlocking {
            val deleteCommand = command.copy(commandType = ChannelRolePolicyCommandType.DELETE, permissions = null)
            fixture.stubPolicyManagerCommand(
                deleteCommand,
                existingPermissions = jsonMapper.createObjectNode().put("message_manage", false),
            )
            val result = slot<ObjectNode>()
            coEvery { fixture.inboxRepository.insert(deleteCommand, capture(result)) } returns Unit

            fixture.processor.process(deleteCommand)

            assertEquals("FORBIDDEN", result.captured.at("/error/code").stringValue())
            coVerify(exactly = 0) { fixture.policyRepository.deletePolicy(any(), any(), any()) }
        }

        @Test
        fun `요청한 역할이 같은 팀에 없으면 정책을 변경하지 않는다`() = runBlocking {
            val result = slot<ObjectNode>()
            fixture.stubActiveCommand(role = null)
            coEvery { fixture.inboxRepository.insert(command, capture(result)) } returns Unit

            fixture.processor.process(command)

            assertEquals(
                "ROLE_NOT_FOUND",
                result.captured.at("/error/code").stringValue(),
            )
            coVerify(exactly = 0) { fixture.policyRepository.upsertPolicy(any(), any(), any(), any()) }
        }

        @Test
        fun `요청자가 팀에서 제거됐으면 정책을 변경하지 않는다`() = runBlocking {
            val result = slot<ObjectNode>()
            fixture.stubActiveCommand(actorDeleted = true)
            coEvery { fixture.inboxRepository.insert(command, capture(result)) } returns Unit

            fixture.processor.process(command)

            assertEquals(
                "ACTOR_NOT_MEMBER",
                result.captured.at("/error/code").stringValue(),
            )
            coVerify(exactly = 0) { fixture.policyRepository.upsertPolicy(any(), any(), any(), any()) }
        }

        @Test
        fun `채널 삭제가 먼저 반영됐으면 대기하던 UPSERT를 CHANNEL_DELETED로 종료한다`() = runBlocking {
            val result = slot<ObjectNode>()
            fixture.stubActiveCommand(channel = deletedChannel)
            coEvery { fixture.inboxRepository.insert(command, capture(result)) } returns Unit

            fixture.processor.process(command)

            assertEquals("FAILED", result.captured.get("status")?.stringValue(null))
            assertEquals(
                "CHANNEL_DELETED",
                result.captured.at("/error/code").stringValue(),
            )
            coVerify(exactly = 0) { fixture.policyRepository.upsertPolicy(any(), any(), any(), any()) }
        }

        @Test
        fun `채널 삭제가 먼저 반영됐으면 대기하던 DELETE도 CHANNEL_DELETED로 종료한다`() = runBlocking {
            val deleteCommand = command.copy(commandType = ChannelRolePolicyCommandType.DELETE, permissions = null)
            val result = slot<ObjectNode>()
            fixture.stubActiveCommand(command = deleteCommand, channel = deletedChannel)
            coEvery {
                fixture.inboxRepository.insert(deleteCommand, capture(result))
            } returns Unit

            fixture.processor.process(deleteCommand)

            assertEquals(
                "CHANNEL_DELETED",
                result.captured.at("/error/code").stringValue(),
            )
            coVerify(exactly = 0) { fixture.policyRepository.deletePolicy(any(), any(), any()) }
        }

        @Test
        fun `채널이 요청한 팀에 속하지 않으면 정책을 변경하지 않는다`() = runBlocking {
            val result = slot<ObjectNode>()
            fixture.stubActiveCommand(channel = activeChannel.copy(teamId = command.teamId + 1))
            coEvery { fixture.inboxRepository.insert(command, capture(result)) } returns Unit

            fixture.processor.process(command)

            assertEquals(
                "CHANNEL_TEAM_MISMATCH",
                result.captured.at("/error/code").stringValue(),
            )
            coVerify(exactly = 0) { fixture.policyRepository.upsertPolicy(any(), any(), any(), any()) }
        }

        @Test
        fun `채널 projection이 아직 없으면 결과를 남기지 않고 재시도하도록 실패한다`() {
            fixture.stubActiveCommand(channel = null)

            assertThrows<ChannelRolePolicyProjectionNotReadyException> {
                runBlocking { fixture.processor.process(command) }
            }

            coVerify(exactly = 0) { fixture.inboxRepository.insert(any(), any()) }
            coVerify(exactly = 0) { fixture.policyRepository.upsertPolicy(any(), any(), any(), any()) }
        }
    }

    private class Fixture {
        val policyRepository = mockk<ChannelRolePolicyRepository>(relaxed = true)
        val roleRepository = mockk<TeamRoleRepository>()
        val assignmentRepository = mockk<TeamRoleAssignmentRepository>()
        val memberRepository = mockk<TeamMemberProjectionRepository>()
        val channelRepository = mockk<ChannelLifecycleProjectionRepository>()
        val inboxRepository = mockk<ChannelRolePolicyCommandInboxRepository>(relaxed = true)
        val outboxRepository = mockk<PreferenceOutboxRepository>(relaxed = true)
        val transactionManager = mockk<PreferenceTransactionManager>()
        val readiness = mockk<ProjectionReadinessView>()

        val initialAccess = mockk<InitialResourceAccessRepository>(relaxed = true)
        val processor = ChannelRolePolicyCommandProcessor(
            policyRepository,
            roleRepository,
            assignmentRepository,
            memberRepository,
            channelRepository,
            inboxRepository,
            transactionManager,
            outboxRepository,
            readiness,
            initialAccess,
            mockk(relaxed = true),
        )

        fun stubActiveCommand(
            command: ChannelRolePolicyCommand = ChannelRolePolicyCommandProcessorTest.command,
            role: TeamRoleDefinition? = sameTeamRole,
            actorDeleted: Boolean = false,
            actorRole: String = "ADMIN",
            channel: ChannelLifecycleProjection? = activeChannel,
        ) {
            coEvery { assignmentRepository.findMemberRoles(command.teamId) } returns
                listOf(AccountTeamRole(command.actorId, command.teamId, 999L))
            coEvery { roleRepository.findRoles(command.teamId) } returns
                listOf(sameTeamRole.copy(id = 999L, permissions = mapOf("administrator" to true)))
            every { readiness.isReady } returns true
            coEvery { transactionManager.write<Unit>(any()) } coAnswers {
                firstArg<suspend () -> Unit>().invoke()
            }
            coEvery { inboxRepository.findMatches(command) } returns
                ProcessedCommandMatches(null, null)
            coEvery { channelRepository.findForUpdate(command.channelId) } returns channel
            coEvery {
                policyRepository.findPolicy(command.teamId, command.channelId, command.roleId)
            } returns
                null
            coEvery { roleRepository.isTeamDeleted(command.teamId) } returns false
            coEvery { memberRepository.findByTeamIdAndAccountIdForShare(command.teamId, command.actorId) } returns
                TeamMemberProjection(
                    teamId = command.teamId,
                    accountId = command.actorId,
                    builtInRole = actorRole,
                    deleted = actorDeleted,
                    sourceOccurredAt = command.actorMembershipVersion,
                )
            if (!actorDeleted) {
                coEvery { roleRepository.findRole(command.teamId, command.roleId) } returns role
            }
        }

        fun stubPolicyManagerCommand(
            command: ChannelRolePolicyCommand,
            target: TeamRoleDefinition = sameTeamRole,
            existingPermissions: ObjectNode? = null,
        ) {
            stubActiveCommand(
                command,
                target,
                actorRole = "MEMBER",
                channel = activeChannel,
            )
            coEvery { assignmentRepository.findMemberRoles(command.teamId) } returns
                listOf(AccountTeamRole(command.actorId, command.teamId, 20L))
            coEvery { roleRepository.findRoles(command.teamId) } returns
                listOf(sameTeamRole.copy(id = 20L, priority = 100, permissions = mapOf("manage_roles" to true)))
            coEvery {
                policyRepository.canAccess(
                    command.teamId,
                    command.actorId,
                    command.channelId,
                    "message_read",
                    false,
                )
            } returns true
            coEvery {
                policyRepository.findPolicy(command.teamId, command.channelId, command.roleId)
            } returns
                existingPermissions?.let {
                    ChannelRolePolicyState(command.teamId, command.channelId, command.roleId, it, command.submittedAt)
                }
            coEvery {
                policyRepository.upsertPolicy(command.teamId, command.channelId, command.roleId, any())
            } coAnswers {
                ChannelRolePolicyState(command.teamId, command.channelId, command.roleId, arg(3), command.submittedAt)
            }
        }
    }

    private companion object {
        val command = ChannelRolePolicyCommand(
            operationId = "00000000-0000-0000-0000-000000000001",
            idempotencyKey = "policy-upsert-1",
            requestHash = "a".repeat(64),
            commandType = ChannelRolePolicyCommandType.UPSERT,
            teamId = 7L,
            channelId = 8L,
            roleId = 9L,
            actorId = 10L,
            actorMembershipVersion = Instant.parse("2026-08-30T01:02:03Z"),
            permissions = jsonMapper.createObjectNode().put("message_read", false),
            submittedAt = Instant.parse("2026-08-30T01:02:04Z"),
        )
        val activeChannel = ChannelLifecycleProjection(
            channelId = command.channelId,
            teamId = command.teamId,
            deleted = false,
            sourceOccurredAt = Instant.parse("2026-08-30T01:00:00Z"),
            isPrivate = false,
            channelType = "TEXT",
        )
        val deletedChannel = activeChannel.copy(
            deleted = true,
            sourceOccurredAt = Instant.parse("2026-08-30T01:02:04Z"),
        )
        val sameTeamRole = TeamRoleDefinition(
            id = command.roleId,
            teamId = command.teamId,
            name = "Restricted",
            colorHex = "#123ABC",
            priority = 30,
            mentionable = false,
            permissions = emptyMap(),
            createdAt = OffsetDateTime.parse("2026-08-30T01:00:00Z"),
            updatedAt = null,
        )
    }
}
