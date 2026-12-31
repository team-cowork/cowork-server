package com.cowork.preference.domain.accountrole.service.impl

import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import com.cowork.preference.domain.accountrole.event.AccountRoleEvents
import com.cowork.preference.domain.accountrole.policy.AccountRolePolicy
import com.cowork.preference.domain.accountrole.presentation.data.request.AccountRoleRequest
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.domain.accountrole.service.AccountRoleAuthorization
import com.cowork.preference.domain.accountrole.service.CreateAccountRoleService
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import com.cowork.preference.global.validation.requireValid
import jakarta.validation.Validator
import org.vaxcer.core.Service

@Service
class CreateAccountRoleServiceImpl(
    private val accountRoleAuthorization: AccountRoleAuthorization,
    private val accountRoleRepository: AccountRoleRepository,
    private val validator: Validator,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : CreateAccountRoleService {
    override suspend fun execute(requester: RequesterContext, request: AccountRoleRequest): AccountRoleDefinition {
        validator.requireValid(request)
        val (name, permissions) = request
        AccountRolePolicy.validatePermissions(permissions)
        return accountRoleAuthorization.withManagementPermission(requester) { policies ->
            accountRoleAuthorization.requireGrantablePermissions(permissions, policies)
            val role = accountRoleRepository.create(name, permissions)
            preferenceOutboxRepository.enqueue(AccountRoleEvents.roleChanged(role))
            role
        }
    }
}
