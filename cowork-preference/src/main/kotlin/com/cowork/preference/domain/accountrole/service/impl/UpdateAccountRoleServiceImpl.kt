package com.cowork.preference.domain.accountrole.service.impl

import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import com.cowork.preference.domain.accountrole.event.AccountRoleEvents
import com.cowork.preference.domain.accountrole.policy.AccountRolePolicy
import com.cowork.preference.domain.accountrole.presentation.data.request.AccountRoleRequest
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.domain.accountrole.service.AccountRoleAuthorization
import com.cowork.preference.domain.accountrole.service.UpdateAccountRoleService
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.security.RequesterContext
import com.cowork.preference.global.validation.requireValid
import jakarta.validation.Validator
import org.vaxcer.core.Service

@Service
class UpdateAccountRoleServiceImpl(
    private val accountRoleAuthorization: AccountRoleAuthorization,
    private val accountRoleRepository: AccountRoleRepository,
    private val validator: Validator,
    private val preferenceOutboxRepository: PreferenceOutboxRepository,
) : UpdateAccountRoleService {
    override suspend fun execute(
        requester: RequesterContext,
        roleId: Long,
        request: AccountRoleRequest,
    ): AccountRoleDefinition {
        validator.requireValid(request)
        val (name, permissions) = request
        AccountRolePolicy.validatePermissions(permissions)
        return accountRoleAuthorization.withManagementPermission(requester) { policies ->
            accountRoleAuthorization.requireGrantablePermissions(permissions, policies)
            val role = requireNotNull(accountRoleRepository.update(roleId, name, permissions)) {
                "역할을 찾을 수 없거나 기본 역할 이름을 변경할 수 없습니다."
            }
            require(
                !role.isDefault || AccountRolePolicy.operationalActions.none {
                    permissions[it].booleanOrNull() == true
                },
            ) {
                "기본 역할에는 운영 권한을 부여할 수 없습니다."
            }
            preferenceOutboxRepository.enqueue(AccountRoleEvents.roleChanged(role))
            role
        }
    }
}
