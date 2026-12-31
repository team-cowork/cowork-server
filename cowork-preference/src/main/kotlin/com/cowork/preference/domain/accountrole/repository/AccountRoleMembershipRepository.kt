package com.cowork.preference.domain.accountrole.repository

import org.vaxcer.core.Repository
import org.vaxcer.data.Select

@Repository
interface AccountRoleMembershipRepository {
    @Select(
        """
        SELECT r.id FROM tb_account_role_definitions r
        JOIN tb_account_role_assignments a ON a.role_id = r.id
        WHERE a.account_id = :accountId AND NOT a.deleted AND NOT r.deleted AND NOT r.is_default
        ORDER BY r.id
        """,
    )
    suspend fun findRoleIdsByAccountId(accountId: Long): List<Long>
}
