package com.cowork.preference.domain.accountrole.service

import com.cowork.preference.domain.access.exception.ResourceAccessDeniedException
import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import com.cowork.preference.domain.accountrole.event.AccountRoleEvents
import com.cowork.preference.domain.accountrole.policy.AccountRolePolicy
import com.cowork.preference.domain.accountrole.presentation.data.request.AccountRoleRequest
import com.cowork.preference.domain.accountrole.repository.AccountRoleMembershipRepository
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.domain.accountrole.service.impl.CreateAccountRoleServiceImpl
import com.cowork.preference.domain.accountrole.service.impl.QueryMemberAccountRolesServiceImpl
import com.cowork.preference.domain.accountrole.service.impl.QueryMyAccountRolesServiceImpl
import com.cowork.preference.domain.accountrole.service.impl.UpdateAccountRoleServiceImpl
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.emptyJsonObject
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vaxcer.web.validation.JakartaBodyValidator
import java.time.Instant

class AccountRoleServiceTest :
    DescribeSpec({
        val repository = mockk<AccountRoleRepository>()
        val outbox = mockk<PreferenceOutboxRepository>(relaxUnitFun = true)
        val transactionManager = mockk<PreferenceTransactionManager>()

        val validator = JakartaBodyValidator.createDefaultValidator()
        afterSpec { (validator as AutoCloseable).close() }
        val authorization = AccountRoleAuthorization(repository, transactionManager)
        val create =
            CreateAccountRoleServiceImpl(
                authorization,
                repository,
                validator,
                outbox,
            )
        val update = UpdateAccountRoleServiceImpl(authorization, repository, validator, outbox)
        val memberships = mockk<AccountRoleMembershipRepository>()
        val memberRoles = QueryMemberAccountRolesServiceImpl(transactionManager, repository, memberships)
        val myRoles = QueryMyAccountRolesServiceImpl(transactionManager, memberships)
        val requester = RequesterContext(7L)
        beforeEach {
            clearMocks(repository, memberships, outbox, transactionManager)
            coEvery { transactionManager.write<AccountRoleDefinition>(any()) } coAnswers {
                firstArg<suspend () -> AccountRoleDefinition>().invoke()
            }
            coEvery { repository.findPermissionsByAccountId(7L) } returns emptyList()
        }

        it("관리 권한이 회수되면 역할을 관리할 수 없다") {
            shouldThrow<ResourceAccessDeniedException> {
                create.execute(requester, AccountRoleRequest("themoment-admin", emptyJsonObject))
            }
            coVerify(exactly = 0) { repository.create(any(), any()) }
        }

        it("관리 권한만 가진 사용자는 보유하지 않은 생성 권한을 부여할 수 없다") {
            coEvery { repository.findPermissionsByAccountId(7L) } returns listOf(mapOf("manage_account_roles" to true))
            shouldThrow<ResourceAccessDeniedException> {
                create.execute(
                    requester,
                    AccountRoleRequest("creator", buildJsonObject { put("create_team", true) }),
                )
            }
        }

        it("역할 이름과 무관하게 보유한 권한을 조립해서 역할을 만든다") {
            coEvery { repository.findPermissionsByAccountId(7L) } returns
                listOf(mapOf("manage_account_roles" to true), mapOf("create_team" to true))
            val permissions = buildJsonObject { put("create_team", true) }
            val result = AccountRoleDefinition(3L, "themoment-admin", permissions, false, false, Instant.EPOCH)
            coEvery { repository.create("themoment-admin", permissions) } returns result
            create.execute(requester, AccountRoleRequest("themoment-admin", permissions)) shouldBe result
        }

        it("기본 역할의 팀 생성 권한을 바꾸면 변경 이벤트를 기록한다") {
            val permissions = buildJsonObject { put(AccountRolePolicy.CREATE_TEAM, true) }
            val role = AccountRoleDefinition(3L, "member", permissions, true, false, Instant.EPOCH)
            coEvery { repository.findPermissionsByAccountId(requester.userId) } returns
                listOf(mapOf(AccountRolePolicy.MANAGE_ROLES to true, AccountRolePolicy.CREATE_TEAM to true))
            coEvery { repository.update(role.id, role.name, permissions) } returns role

            update.execute(requester, role.id, AccountRoleRequest(role.name, permissions)) shouldBe role

            coVerify(exactly = 1) { outbox.enqueue(AccountRoleEvents.roleChanged(role)) }
        }

        it("기본 역할에 운영 권한을 부여하면 변경 이벤트를 기록하지 않는다") {
            val permissions = buildJsonObject { put("manage_global_roadmaps", true) }
            val role = AccountRoleDefinition(3L, "member", permissions, true, false, Instant.EPOCH)
            coEvery { repository.findPermissionsByAccountId(requester.userId) } returns
                listOf(mapOf(AccountRolePolicy.MANAGE_ROLES to true, "manage_global_roadmaps" to true))
            coEvery { repository.update(role.id, role.name, permissions) } returns role

            shouldThrow<IllegalArgumentException> {
                update.execute(requester, role.id, AccountRoleRequest(role.name, permissions))
            }.message shouldBe "기본 역할에는 운영 권한을 부여할 수 없습니다."

            coVerify(exactly = 0) { outbox.enqueue(any()) }
        }

        it("역할 이름이 공백이거나 50자를 초과하면 권한 검사 전에 거부한다") {
            for (name in listOf("", "\u00A0", "가".repeat(51))) {
                shouldThrow<IllegalArgumentException> {
                    create.execute(requester, AccountRoleRequest(name, emptyJsonObject))
                }.message shouldBe "역할 이름은 1자 이상 50자 이하여야 합니다."
            }
            validator.validate(AccountRoleRequest("가".repeat(50), emptyJsonObject)).isEmpty() shouldBe
                true
        }

        it("문자열이 아닌 이름과 JSON 객체가 아닌 권한은 입력 오류를 반환한다") {
            shouldThrow<IllegalArgumentException> {
                AccountRoleRequest.from(
                    buildJsonObject {
                        put("name", 7)
                        put("permissions", emptyJsonObject)
                    },
                )
            }.message shouldBe "역할 이름이 필요합니다."
            shouldThrow<IllegalArgumentException> {
                AccountRoleRequest.from(
                    buildJsonObject {
                        put("name", "member")
                        put("permissions", "true")
                    },
                )
            }.message shouldBe "역할 권한이 필요합니다."
        }

        it("지원하지 않는 정책과 불리언이 아닌 권한을 거부한다") {
            shouldThrow<IllegalArgumentException> {
                AccountRolePolicy.validatePermissions(buildJsonObject { put("unknown", true) })
            }
            shouldThrow<IllegalArgumentException> {
                AccountRolePolicy.validatePermissions(buildJsonObject { put("create_team", "true") })
            }
            AccountRolePolicy.allows(listOf(mapOf("unknown" to true)), "unknown") shouldBe false
        }

        it("본인의 역할은 조회할 수 있지만 관리 권한 없이 타인의 역할을 조회할 수 없다") {
            coEvery { transactionManager.write<List<Long>>(any()) } coAnswers {
                firstArg<suspend () -> List<Long>>().invoke()
            }
            coEvery { memberships.findRoleIdsByAccountId(7L) } returns listOf(1L)
            myRoles.execute(requester) shouldBe listOf(1L)
            shouldThrow<ResourceAccessDeniedException> { memberRoles.execute(requester, 8L) }
            coVerify(exactly = 0) { memberships.findRoleIdsByAccountId(8L) }
        }
    })
