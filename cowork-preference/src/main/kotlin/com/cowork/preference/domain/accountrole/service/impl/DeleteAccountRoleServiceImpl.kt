package com.cowork.preference.domain.accountrole.service.impl

import com.cowork.preference.domain.accountrole.event.AccountRoleEvents
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.domain.accountrole.service.AccountRoleAuthorization
import com.cowork.preference.domain.accountrole.service.DeleteAccountRoleService
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import org.vaxcer.core.Service

@Service
class DeleteAccountRoleServiceImpl(
    private val accountRoleAuthorization: AccountRoleAuthorization,
    private val accountRoleRepository: AccountRoleRepository,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : DeleteAccountRoleService {
    override suspend fun execute(requester: RequesterContext, roleId: Long) =
        accountRoleAuthorization.withManagementPermission(requester) {
            val role = requireNotNull(accountRoleRepository.softDelete(roleId)) {
                "기본 역할은 삭제할 수 없으며 대상 역할이 존재해야 합니다."
            }
            preferenceOutboxRepository.enqueue(AccountRoleEvents.roleChanged(role))
        }
}
