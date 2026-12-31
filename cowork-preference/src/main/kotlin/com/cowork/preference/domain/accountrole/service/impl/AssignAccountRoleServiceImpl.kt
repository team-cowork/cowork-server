package com.cowork.preference.domain.accountrole.service.impl

import com.cowork.preference.domain.accountrole.event.AccountRoleEvents
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.domain.accountrole.service.AccountRoleAuthorization
import com.cowork.preference.domain.accountrole.service.AssignAccountRoleService
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Service

@Service
class AssignAccountRoleServiceImpl(
    private val accountRoleAuthorization: AccountRoleAuthorization,
    private val accountRoleRepository: AccountRoleRepository,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : AssignAccountRoleService {
    override suspend fun execute(requester: RequesterContext, roleId: Long, accountId: Long) =
        accountRoleAuthorization.withManagementPermission(requester) { policies ->
            val role = accountRoleRepository.findActiveByIdForShare(roleId)
                ?: throw IllegalArgumentException("계정 역할을 찾을 수 없습니다.")
            accountRoleAuthorization.requireGrantablePermissions(role.permissions, policies)
            require(roleId > 0 && accountId > 0) { "역할과 사용자 ID는 양수여야 합니다." }
            require(!role.isDefault) { "직접 부여할 수 있는 역할을 찾을 수 없습니다." }
            val assignment = accountRoleRepository.saveAssignment(roleId, accountId, deleted = false)
            preferenceOutboxRepository.enqueue(AccountRoleEvents.assignmentChanged(assignment))
        }
}
