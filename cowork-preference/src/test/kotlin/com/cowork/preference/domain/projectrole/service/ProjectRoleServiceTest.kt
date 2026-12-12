package com.cowork.preference.domain.projectrole.service

import com.cowork.preference.domain.access.exception.ResourceAccessDeniedException
import com.cowork.preference.domain.access.projection.project.entity.ProjectLifecycleProjection
import com.cowork.preference.domain.access.projection.project.repository.ProjectLifecycleProjectionRepository
import com.cowork.preference.domain.access.projection.team.model.TeamMemberProjection
import com.cowork.preference.domain.access.projection.team.repository.TeamMemberProjectionRepository
import com.cowork.preference.domain.access.repository.InitialResourceAccessRepository
import com.cowork.preference.domain.access.service.ProjectAccessGuard
import com.cowork.preference.domain.projectrole.model.ProjectPermissions
import com.cowork.preference.domain.projectrole.model.ProjectRoleDefinition
import com.cowork.preference.domain.projectrole.presentation.data.request.CreateProjectRoleRequest
import com.cowork.preference.domain.projectrole.repository.ProjectAccessStateRepository
import com.cowork.preference.domain.projectrole.repository.ProjectRoleRepository
import com.cowork.preference.domain.projectrole.service.impl.AssignProjectRoleServiceImpl
import com.cowork.preference.domain.projectrole.service.impl.CreateProjectRoleServiceImpl
import com.cowork.preference.domain.projectrole.service.impl.DeleteProjectRoleServiceImpl
import com.cowork.preference.domain.projectrole.service.impl.RevokeProjectRoleServiceImpl
import com.cowork.preference.domain.teamrole.model.TeamRoleDefinition
import com.cowork.preference.domain.teamrole.repository.TeamRoleRepository
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.jsonMapper
import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import com.cowork.preference.global.security.RequesterContext
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.vaxcer.web.validation.JakartaBodyValidator
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.node.ObjectNode
import java.time.Instant

class ProjectRoleServiceTest {

    private val projectId = 3L
    private val roleName = "Reviewer"
    private val permissions = jsonMapper.createObjectNode().put("write", true)
    private val requester = RequesterContext(217L)
    private val targetId = 218L
    private val teamId = 5L
    private lateinit var repository: ProjectRoleRepository
    private lateinit var createProjectRoleService: CreateProjectRoleService
    private lateinit var deleteProjectRoleService: DeleteProjectRoleService
    private lateinit var assignProjectRoleService: AssignProjectRoleService
    private lateinit var revokeProjectRoleService: RevokeProjectRoleService
    private lateinit var guard: ProjectAccessGuard
    private lateinit var teamRoles: TeamRoleRepository
    private lateinit var initialAccess: InitialResourceAccessRepository

    private val transactionManager = mockk<PreferenceTransactionManager>()
    private val access = mockk<ProjectAccessStateRepository>(relaxed = true)

    @BeforeEach
    fun setUp() {
        repository = mockk(relaxed = true)

        initialAccess = mockk(relaxed = true)

        val projects = mockk<ProjectLifecycleProjectionRepository>()
        val members = mockk<TeamMemberProjectionRepository>()
        val readiness = mockk<ProjectionReadinessView>()
        teamRoles = mockk()
        every { readiness.isReady } returns true
        coEvery { projects.findById(projectId) } returns
            ProjectLifecycleProjection(projectId, teamId, false, Instant.EPOCH)
        coEvery { members.findByTeamIdAndAccountId(teamId, any()) } coAnswers {
            TeamMemberProjection(teamId, arg(1), "MEMBER", false, Instant.EPOCH)
        }
        coEvery { repository.effectivePermissions(projectId, requester.userId) } returns
            ProjectPermissions(read = true, write = true)
        coEvery { repository.findMemberRoles(projectId) } returns emptyList()
        coEvery { teamRoles.findAccountRoles(teamId, requester.userId) } returns listOf(
            TeamRoleDefinition(1, teamId, "manager", "#99AAB5", 10, false, mapOf("manage_roles" to true), null, null),
        )
        coEvery { teamRoles.findAccountRoles(teamId, targetId) } returns listOf(
            TeamRoleDefinition(2, teamId, "member", "#99AAB5", 5, false, emptyMap(), null, null),
        )
        guard = ProjectAccessGuard(projects, members, readiness, repository, teamRoles)
        coEvery { transactionManager.write<Unit>(any<suspend () -> Unit>()) } coAnswers {
            firstArg<suspend () -> Unit>().invoke()
        }
        createProjectRoleService =
            CreateProjectRoleServiceImpl(
                repository,
                transactionManager,
                initialAccess,
                guard,
                validator,
            )
        deleteProjectRoleService =
            DeleteProjectRoleServiceImpl(repository, transactionManager, access, initialAccess, guard)
        assignProjectRoleService =
            AssignProjectRoleServiceImpl(repository, transactionManager, access, initialAccess, guard)
        revokeProjectRoleService =
            RevokeProjectRoleServiceImpl(repository, transactionManager, access, initialAccess, guard)
    }

    @Nested
    inner class CreateRole {

        @Test
        fun `역할 이름 검증은 권한 검사 전에 실행된다`() = runBlocking {
            val request = CreateProjectRoleRequest("\u00A0", permissions)
            val error = assertThrows<IllegalArgumentException> {
                createProjectRoleService.execute(projectId, requester, request)
            }
            assertEquals("Invalid roleName", error.message)
            coVerify(exactly = 0) { repository.findRole(any(), any()) }
        }

        @Test
        fun `같은 이름의 역할이 있으면 중복 역할을 생성하지 않는다`() = runBlocking {
            coEvery { repository.findRole(projectId, roleName) } returns
                ProjectRoleDefinition(projectId, roleName, permissions)

            val result =
                runCatching {
                    createProjectRoleService.execute(
                        projectId,
                        requester,
                        CreateProjectRoleRequest(roleName, permissions),
                    )
                }

            assertTrue(result.exceptionOrNull() is IllegalStateException)
            coVerify(exactly = 0) { repository.insertRole(any(), any(), any(), any()) }
        }

        @Test
        fun `같은 이름의 역할이 없으면 역할을 생성해 반환한다`() = runBlocking {
            coEvery { repository.findRole(projectId, roleName) } returns null

            val result =
                runCatching {
                    createProjectRoleService.execute(
                        projectId,
                        requester,
                        CreateProjectRoleRequest(roleName, permissions),
                    )
                }

            assertEquals(ProjectRoleDefinition(projectId, roleName, permissions), result.getOrThrow())
            coVerify(exactly = 1) { repository.insertRole(projectId, roleName, permissions, 0) }
        }
    }

    @Test
    fun `역할 부여와 회수는 같은 트랜잭션에서 접근 권한을 다시 계산한다`() = runBlocking {
        var transactionActive = false
        coEvery { transactionManager.write<Unit>(any()) } coAnswers {
            transactionActive = true
            try {
                firstArg<suspend () -> Unit>().invoke()
            } finally {
                transactionActive = false
            }
        }
        coEvery { repository.assignRole(targetId, projectId, roleName) } answers { assertTrue(transactionActive) }
        coEvery { repository.removeRole(targetId, projectId, roleName) } answers { assertTrue(transactionActive) }
        coEvery { access.refresh(projectId) } answers { assertTrue(transactionActive) }
        coEvery { repository.findRole(projectId, roleName) } returns
            ProjectRoleDefinition(projectId, roleName, permissions, 20)
        assignProjectRoleService.execute(targetId, projectId, roleName, requester)
        revokeProjectRoleService.execute(targetId, projectId, roleName, requester)
        coVerify(exactly = 2) { transactionManager.write<Unit>(any()) }
        coVerify(exactly = 2) { access.refresh(projectId) }
        coVerify { repository.assignRole(targetId, projectId, roleName) }
        coVerify { repository.removeRole(targetId, projectId, roleName) }
    }

    @Nested
    inner class DeleteRole {

        @Test
        fun `대상 역할이 없으면 삭제하지 않는다`() = runBlocking {
            coEvery { repository.findRole(projectId, roleName) } returns null

            val result = runCatching { deleteProjectRoleService.execute(projectId, roleName, requester) }

            assertTrue(result.exceptionOrNull() is NoSuchElementException)
            coVerify(exactly = 0) { repository.deleteRole(any(), any()) }
        }
    }

    @Nested
    inner class AssignRole {

        @Test
        fun `대상 역할이 없으면 멤버에게 할당하지 않는다`() = runBlocking {
            coEvery { repository.findRole(projectId, roleName) } returns null

            val result = runCatching { assignProjectRoleService.execute(targetId, projectId, roleName, requester) }

            assertTrue(result.exceptionOrNull() is NoSuchElementException)
            coVerify(exactly = 0) { repository.assignRole(any(), any(), any()) }
        }
    }

    @Test
    fun `역할 해제 실행 전에 같은 이름으로 거부 역할이 생기면 본인 역할도 제거하지 않는다`() = runBlocking {
        coEvery { repository.findRole(projectId, roleName) } returns null
        guard.requireRoleRemoval(projectId, requester, roleName, requester.userId)
        replaceRoleOnTransactionEntry(jsonMapper.createObjectNode().put("read", false))

        assertThrows<ResourceAccessDeniedException> {
            revokeProjectRoleService.execute(requester.userId, projectId, roleName, requester)
        }

        coVerify(exactly = 0) { repository.removeRole(any(), any(), any()) }
        coVerify(exactly = 0) { initialAccess.claim(any(), any()) }
    }

    @Test
    fun `역할 삭제 실행 전에 허용 역할이 거부 역할로 바뀌면 삭제하지 않는다`() = runBlocking {
        coEvery { repository.findRole(projectId, roleName) } returns
            ProjectRoleDefinition(projectId, roleName, permissions)
        guard.requireRoleDeletion(projectId, requester, roleName)
        replaceRoleOnTransactionEntry(jsonMapper.createObjectNode().put("write", false))

        val result = runCatching { deleteProjectRoleService.execute(projectId, roleName, requester) }

        assertTrue(result.exceptionOrNull() is ResourceAccessDeniedException)
        coVerify(exactly = 0) { repository.deleteRole(any(), any()) }
        coVerify(exactly = 0) { initialAccess.claim(any(), any()) }
    }

    @Test
    fun `역할 제거 실행 전에 역할 관리 권한을 잃으면 본인 역할도 제거하지 않는다`() = runBlocking {
        coEvery { repository.findRole(projectId, roleName) } returns
            ProjectRoleDefinition(projectId, roleName, permissions)
        guard.requireRoleRemoval(projectId, requester, roleName, requester.userId)
        coEvery { transactionManager.write<Unit>(any<suspend () -> Unit>()) } coAnswers {
            coEvery { teamRoles.findAccountRoles(teamId, requester.userId) } returns emptyList()
            firstArg<suspend () -> Unit>().invoke()
        }

        assertThrows<ResourceAccessDeniedException> {
            revokeProjectRoleService.execute(requester.userId, projectId, roleName, requester)
        }

        coVerify(exactly = 0) { repository.removeRole(any(), any(), any()) }
        coVerify(exactly = 0) { initialAccess.claim(any(), any()) }
    }

    private fun replaceRoleOnTransactionEntry(currentPermissions: ObjectNode) {
        coEvery { transactionManager.write<Unit>(any<suspend () -> Unit>()) } coAnswers {
            coEvery { repository.findRole(projectId, roleName) } returns
                ProjectRoleDefinition(projectId, roleName, currentPermissions)
            firstArg<suspend () -> Unit>().invoke()
        }
    }

    @Test
    fun `역할 할당 실행 전에 더 높은 권한의 역할로 교체되면 할당하지 않는다`() = runBlocking {
        coEvery { repository.findRole(projectId, roleName) } returns
            ProjectRoleDefinition(projectId, roleName, permissions)
        guard.requireRoleAssignment(projectId, requester, roleName, targetId)
        replaceRoleOnTransactionEntry(jsonMapper.createObjectNode().put("manage", true))

        val result = runCatching { assignProjectRoleService.execute(targetId, projectId, roleName, requester) }

        assertTrue(result.exceptionOrNull() is ResourceAccessDeniedException)
        coVerify(exactly = 0) { repository.assignRole(any(), any(), any()) }
        coVerify(exactly = 0) { initialAccess.claim(any(), any()) }
    }

    @Test
    fun `역할 생성 실행 전에 권한을 잃으면 이미 승인했던 역할도 생성하지 않는다`() = runBlocking {
        coEvery { repository.findRole(projectId, roleName) } returns null
        guard.requireRoleCreation(projectId, requester, permissions)
        coEvery { transactionManager.write<Unit>(any<suspend () -> Unit>()) } coAnswers {
            coEvery { repository.effectivePermissions(projectId, requester.userId) } returns
                ProjectPermissions(read = true)
            firstArg<suspend () -> Unit>().invoke()
        }

        val result =
            runCatching {
                createProjectRoleService.execute(projectId, requester, CreateProjectRoleRequest(roleName, permissions))
            }

        assertTrue(result.exceptionOrNull() is ResourceAccessDeniedException)
        coVerify(exactly = 0) { repository.insertRole(any(), any(), any(), any()) }
        coVerify(exactly = 0) { initialAccess.claim(any(), any()) }
    }

    companion object {
        private val validator = JakartaBodyValidator.createDefaultValidator()

        @JvmStatic
        @AfterAll
        fun closeValidator() = (validator as AutoCloseable).close()
    }
}
