package com.cowork.preference.domain.teamrole.command

import com.cowork.preference.domain.access.permission.PermissionKeys
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection
import com.cowork.preference.domain.access.projection.team.repository.TeamMemberProjectionRepository
import com.cowork.preference.domain.channelrole.repository.ChannelAccessStateRepository
import com.cowork.preference.domain.channelrole.repository.ChannelRolePolicyRepository
import com.cowork.preference.domain.projectrole.repository.ProjectAccessStateRepository
import com.cowork.preference.domain.teamrole.command.model.TeamRoleCommand
import com.cowork.preference.domain.teamrole.command.model.TeamRoleCommandRoleInput
import com.cowork.preference.domain.teamrole.command.model.TeamRoleCommandType
import com.cowork.preference.domain.teamrole.command.repository.TeamRoleCommandInboxRepository
import com.cowork.preference.domain.teamrole.model.AccountTeamRole
import com.cowork.preference.domain.teamrole.model.TeamRoleDefinition
import com.cowork.preference.domain.teamrole.model.TeamRolePermissions
import com.cowork.preference.domain.teamrole.repository.TeamAccessStateRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleAssignmentRepository
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.messaging.command.model.ProcessedCommandMatches
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.projection.readiness.ProjectionReadiness
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.OffsetDateTime

class TeamRoleCommandProcessorTest {

    private lateinit var fixture: Fixture

    @BeforeEach
    fun setUp() {
        fixture = Fixture()
    }

    @Nested
    inner class CreateRole {

        @Test
        fun `팀 OWNER가 유효하고 중복되지 않은 역할을 만들면 역할을 생성한다`() = runBlocking {
            fixture.stubCommand(createCommand, actorRole = "OWNER")
            coEvery {
                fixture.roleRepository.existsByTeamIdAndName(createCommand.teamId, "Reviewer")
            } returns false
            coEvery {
                fixture.roleRepository.insertRole(
                    createCommand.teamId,
                    "Reviewer",
                    "#5865F2",
                    10,
                    true,
                    TeamRolePermissions.canonicalize(mapOf(PermissionKeys.MANAGE_ROLES to true)),
                )
            } returns role(9L, permissions = mapOf(PermissionKeys.MANAGE_ROLES to true))

            fixture.processor.process(createCommand)

            coVerify(exactly = 1) {
                fixture.roleRepository.insertRole(
                    createCommand.teamId,
                    "Reviewer",
                    "#5865F2",
                    10,
                    true,
                    TeamRolePermissions.canonicalize(mapOf(PermissionKeys.MANAGE_ROLES to true)),
                )
            }
        }

        @Test
        fun `일반 멤버에게 역할 관리 권한이 없으면 역할을 생성하지 않는다`() = runBlocking {
            val result = slot<JsonObject>()
            fixture.stubCommand(createCommand, actorRole = "MEMBER", administrator = false)
            coEvery { fixture.assignmentRepository.findMemberRoles(createCommand.teamId) } returns
                emptyList()
            coEvery { fixture.roleRepository.findRoles(createCommand.teamId) } returns emptyList()
            coEvery { fixture.inboxRepository.insert(createCommand, capture(result)) } returns Unit

            fixture.processor.process(createCommand)

            assertEquals("FORBIDDEN", result.captured.errorCode())
            coVerify(exactly = 0) { fixture.roleRepository.insertRole(any(), any(), any(), any(), any(), any()) }
        }

        @Test
        fun `사용자 정의 역할 관리자는 자신의 최상위 우선순위 이상 역할을 만들 수 없다`() = runBlocking {
            val result = slot<JsonObject>()
            fixture.stubCommand(createCommand, actorRole = "MEMBER", administrator = false)
            coEvery { fixture.assignmentRepository.findMemberRoles(createCommand.teamId) } returns
                listOf(AccountTeamRole(createCommand.actorId, createCommand.teamId, 20L))
            coEvery { fixture.roleRepository.findRoles(createCommand.teamId) } returns
                listOf(role(20L, priority = 10, permissions = mapOf(PermissionKeys.MANAGE_ROLES to true)))
            coEvery { fixture.inboxRepository.insert(createCommand, capture(result)) } returns Unit

            fixture.processor.process(createCommand)

            assertEquals("FORBIDDEN", result.captured.errorCode())
            coVerify(exactly = 0) { fixture.roleRepository.insertRole(any(), any(), any(), any(), any(), any()) }
        }

        @Test
        fun `역할 관리자가 자신에게 없는 권한을 새 역할에 부여할 수 없다`() = runBlocking {
            val command = createCommand.copy(
                role = requireNotNull(
                    createCommand.role,
                ).copy(permissions = mapOf(PermissionKeys.MANAGE_GITHUB to true)),
            )
            val result = slot<JsonObject>()
            fixture.stubCommand(command, actorRole = "MEMBER", administrator = false)
            coEvery { fixture.assignmentRepository.findMemberRoles(command.teamId) } returns
                listOf(AccountTeamRole(command.actorId, command.teamId, 20L))
            coEvery { fixture.roleRepository.findRoles(command.teamId) } returns
                listOf(role(20L, priority = 20, permissions = mapOf(PermissionKeys.MANAGE_ROLES to true)))
            coEvery { fixture.roleRepository.existsByTeamIdAndName(command.teamId, "Reviewer") } returns false
            coEvery { fixture.inboxRepository.insert(command, capture(result)) } returns Unit
            fixture.processor.process(command)
            assertEquals("FORBIDDEN", result.captured.errorCode())
            coVerify(exactly = 0) { fixture.roleRepository.insertRole(any(), any(), any(), any(), any(), any()) }
        }

        @Test
        fun `같은 이름의 역할이 이미 있으면 중복 역할을 생성하지 않는다`() = runBlocking {
            val result = slot<JsonObject>()
            fixture.stubCommand(createCommand, actorRole = "OWNER")
            coEvery {
                fixture.roleRepository.existsByTeamIdAndName(createCommand.teamId, "Reviewer")
            } returns true
            coEvery { fixture.inboxRepository.insert(createCommand, capture(result)) } returns Unit

            fixture.processor.process(createCommand)

            assertEquals(
                "DUPLICATE_ROLE_NAME",
                result.captured.errorCode(),
            )
            coVerify(exactly = 0) { fixture.roleRepository.insertRole(any(), any(), any(), any(), any(), any()) }
        }
    }

    @Nested
    inner class AssignRole {

        @Test
        fun `할당 대상이 팀에서 제거됐으면 역할을 할당하지 않는다`() = runBlocking {
            val result = slot<JsonObject>()
            fixture.stubCommand(assignCommand, actorRole = "OWNER")
            coEvery {
                fixture.memberRepository.findByTeamIdAndAccountIdForShare(
                    assignCommand.teamId,
                    requireNotNull(assignCommand.targetAccountId),
                )
            } returns member(
                requireNotNull(assignCommand.targetAccountId),
                requireNotNull(assignCommand.targetMembershipVersion),
                deleted = true,
            )
            coEvery { fixture.inboxRepository.insert(assignCommand, capture(result)) } returns Unit

            fixture.processor.process(assignCommand)

            assertEquals(
                "TARGET_NOT_MEMBER",
                result.captured.errorCode(),
            )
            coVerify(exactly = 0) { fixture.assignmentRepository.assignRole(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `OWNER라도 사용자 정의 역할을 기본 역할의 예약 이름으로 변경할 수 없다`() = runBlocking {
        val command = createCommand.copy(
            commandType = TeamRoleCommandType.UPDATE,
            roleId = 9L,
            role = requireNotNull(createCommand.role).copy(name = "@everyone"),
        )
        val result = slot<JsonObject>()
        fixture.stubCommand(command, actorRole = "OWNER")
        coEvery { fixture.roleRepository.findRole(command.teamId, 9L) } returns role(9L)
        coEvery { fixture.inboxRepository.insert(command, capture(result)) } returns Unit

        fixture.processor.process(command)

        assertEquals(
            "RESERVED_ROLE_NAME",
            result.captured.errorCode(),
        )
        coVerify(exactly = 0) { fixture.roleRepository.updateRole(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `OWNER도 기본 역할을 삭제할 수 없다`() = runBlocking {
        val command = createCommand.copy(commandType = TeamRoleCommandType.DELETE, role = null, roleId = 9L)
        val result = slot<JsonObject>()
        fixture.stubCommand(command, actorRole = "OWNER")
        coEvery { fixture.roleRepository.findRole(command.teamId, 9L) } returns
            role(9L).copy(isDefault = true)
        coEvery { fixture.inboxRepository.insert(command, capture(result)) } returns Unit
        fixture.processor.process(command)
        assertEquals(
            "DEFAULT_ROLE_PROTECTED",
            result.captured.errorCode(),
        )
        coVerify(exactly = 0) { fixture.roleRepository.deleteRoleWithTombstone(any(), any(), any()) }
    }

    @Test
    fun `프로젝트 기본 권한만 바뀌어도 팀 판정을 다시 발행한다`() = runBlocking {
        val command = createCommand.copy(
            commandType = TeamRoleCommandType.UPDATE,
            roleId = 9L,
            role = requireNotNull(createCommand.role).copy(permissions = mapOf("project_read" to true)),
        )
        fixture.stubCommand(command, actorRole = "OWNER")
        coEvery { fixture.roleRepository.findRole(command.teamId, 9L) } returns role(9L)
        coEvery { fixture.roleRepository.existsByTeamIdAndNameExceptId(any(), any(), any()) } returns false
        coEvery { fixture.roleRepository.updateRole(any(), any(), any(), any(), any(), any()) } returns
            role(9L, permissions = mapOf("project_read" to true))

        fixture.processor.process(command)

        coVerify(exactly = 1) { fixture.teamAccess.refresh(command.teamId) }
    }

    private class Fixture {
        val roleRepository = mockk<TeamRoleRepository>()
        val assignmentRepository = mockk<TeamRoleAssignmentRepository>()
        val memberRepository = mockk<TeamMemberProjectionRepository>()
        val inboxRepository = mockk<TeamRoleCommandInboxRepository>(relaxed = true)
        val outboxRepository = mockk<PreferenceOutboxRepository>(relaxed = true)
        val transactionManager = mockk<PreferenceTransactionManager>()
        val readiness = mockk<ProjectionReadiness>()

        val teamAccess = mockk<TeamAccessStateRepository>(relaxed = true)
        val processor = TeamRoleCommandProcessor(
            roleRepository,
            assignmentRepository,
            memberRepository,
            inboxRepository,
            transactionManager,
            outboxRepository,
            readiness,
            mockk<ChannelRolePolicyRepository>(relaxed = true),
            mockk<ProjectAccessStateRepository>(relaxed = true),
            teamAccess,
            mockk<ChannelAccessStateRepository>(relaxed = true),
        )

        fun stubCommand(command: TeamRoleCommand, actorRole: String, administrator: Boolean = true) {
            coEvery { assignmentRepository.findMemberRoles(command.teamId) } returns
                listOf(AccountTeamRole(command.actorId, command.teamId, 999L))
            coEvery { roleRepository.findRoles(command.teamId) } returns
                listOf(role(999L, priority = Int.MAX_VALUE, permissions = mapOf("administrator" to administrator)))
            every { readiness.isReady } returns true
            coEvery { transactionManager.write<Unit>(any()) } coAnswers {
                firstArg<suspend () -> Unit>().invoke()
            }
            coEvery { inboxRepository.findMatches(command) } returns
                ProcessedCommandMatches(null, null)
            coEvery { roleRepository.isTeamDeleted(command.teamId) } returns false
            coEvery { memberRepository.findByTeamIdAndAccountIdForShare(command.teamId, command.actorId) } returns
                member(command.actorId, command.actorMembershipVersion, builtInRole = actorRole)
        }
    }

    private companion object {
        val createCommand = TeamRoleCommand(
            operationId = "6c4d7dd4-02fb-4ea9-9e28-e2ad548cce0e",
            idempotencyKey = "role-create-1",
            requestHash = "a".repeat(64),
            commandType = TeamRoleCommandType.CREATE,
            teamId = 3L,
            actorId = 7L,
            actorMembershipVersion = Instant.parse("2026-08-27T01:00:00Z"),
            targetAccountId = null,
            targetMembershipVersion = null,
            roleId = null,
            role = TeamRoleCommandRoleInput(
                name = "Reviewer",
                colorHex = "#5865F2",
                priority = 10,
                mentionable = true,
                permissions = mapOf(PermissionKeys.MANAGE_ROLES to true),
            ),
            submittedAt = Instant.parse("2026-08-27T01:01:00Z"),
        )
        val assignCommand = createCommand.copy(
            operationId = "a01769e0-9b8e-4c8f-a006-3bc76d5ea874",
            idempotencyKey = "role-assign-1",
            commandType = TeamRoleCommandType.ASSIGN,
            targetAccountId = 11L,
            targetMembershipVersion = Instant.parse("2026-08-27T01:00:30Z"),
            roleId = 9L,
            role = null,
        )

        fun member(accountId: Long, version: Instant, builtInRole: String = "MEMBER", deleted: Boolean = false) =
            TeamMemberProjection(
                teamId = createCommand.teamId,
                accountId = accountId,
                builtInRole = builtInRole,
                deleted = deleted,
                sourceOccurredAt = version,
            )

        fun role(id: Long, priority: Int = 10, permissions: Map<String, Boolean> = emptyMap()) = TeamRoleDefinition(
            id = id,
            teamId = createCommand.teamId,
            name = "Reviewer",
            colorHex = "#5865F2",
            priority = priority,
            mentionable = true,
            permissions = TeamRolePermissions.canonicalize(permissions),
            createdAt = OffsetDateTime.parse("2026-08-27T01:02:03Z"),
            updatedAt = null,
        )
    }
}

private fun JsonObject.errorCode(): String? = (this["error"] as? JsonObject)?.get("code").stringOrNull()
