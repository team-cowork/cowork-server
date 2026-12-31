package com.cowork.preference.domain.accountrole.repository.impl

import com.cowork.preference.domain.access.permission.PolicyRole
import com.cowork.preference.domain.accountrole.entity.AccountRoleAssignment
import com.cowork.preference.domain.accountrole.entity.AccountRoleDefinition
import com.cowork.preference.domain.accountrole.repository.AccountRoleRepository
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.readJsonObject
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient
import org.vaxcer.data.SqlJson

@Repository
class AccountRoleRepositoryImpl(private val databaseClient: DatabaseClient) : AccountRoleRepository {
    private val roleDefinitions = databaseClient.table("tb_account_role_definitions", AccountRoleDefinition::id) {
        json(AccountRoleDefinition::permissions, JsonObject::toString, ::readJsonObject)
    }

    private val assignments = databaseClient.table(
        "tb_account_role_assignments",
        primaryKey = listOf(AccountRoleAssignment::accountId, AccountRoleAssignment::roleId),
    )

    override suspend fun findActiveByIdForShare(roleId: Long): AccountRoleDefinition? = roleDefinitions.find {
        where(AccountRoleDefinition::id, roleId)
        where(AccountRoleDefinition::deleted, false)
        forShare()
    }.singleOrNull()

    override suspend fun findAllActive(): List<AccountRoleDefinition> = roleDefinitions.find {
        where(AccountRoleDefinition::deleted, false)
        orderBy(AccountRoleDefinition::id)
    }.toList()

    override suspend fun findPolicyRolesByAccountId(accountId: Long): List<PolicyRole> = databaseClient.sql(
        """
        SELECT r.id, r.name, r.is_default, r.permissions FROM tb_account_role_definitions r
        WHERE NOT r.deleted AND (r.is_default OR EXISTS (
            SELECT 1 FROM tb_account_role_assignments a
            WHERE a.role_id = r.id AND a.account_id = :accountId AND NOT a.deleted
        ))
        ORDER BY r.id
        """.trimIndent(),
    ).bind("accountId", accountId).map { row ->
        PolicyRole(
            roleId = row.get<Long>("id"),
            roleName = row.get<String>("name"),
            permissions = readJsonObject(row.get<SqlJson>("permissions").text).mapValues { (_, value) ->
                value.booleanOrNull() ?: false
            },
            isDefault = row.get<Boolean>("is_default"),
        )
    }.list()

    override suspend fun create(name: String, permissions: JsonObject): AccountRoleDefinition = databaseClient.sql(
        "INSERT INTO tb_account_role_definitions (name, permissions) VALUES (:name, :permissions::jsonb) RETURNING *",
    ).bind("name", name).bind("permissions", permissions.toString()).map(roleDefinitions.rowMapper).one()

    override suspend fun update(roleId: Long, name: String, permissions: JsonObject): AccountRoleDefinition? =
        databaseClient.sql(
            """
            UPDATE tb_account_role_definitions SET name = :name, permissions = :permissions::jsonb,
                state_occurred_at = GREATEST(clock_timestamp(), state_occurred_at + INTERVAL '1 microsecond')
            WHERE id = :roleId AND NOT deleted AND (NOT is_default OR name = :name)
            RETURNING *
            """.trimIndent(),
        ).bind("roleId", roleId).bind("name", name).bind("permissions", permissions.toString())
            .map(roleDefinitions.rowMapper).oneOrNull()

    override suspend fun softDelete(roleId: Long): AccountRoleDefinition? = databaseClient.sql(
        """
        UPDATE tb_account_role_definitions SET deleted = TRUE,
            state_occurred_at = GREATEST(clock_timestamp(), state_occurred_at + INTERVAL '1 microsecond')
        WHERE id = :roleId AND NOT is_default
        RETURNING *
        """.trimIndent(),
    ).bind("roleId", roleId).map(roleDefinitions.rowMapper).oneOrNull()

    override suspend fun saveAssignment(roleId: Long, accountId: Long, deleted: Boolean): AccountRoleAssignment =
        databaseClient.sql(
            """
            INSERT INTO tb_account_role_assignments (account_id, role_id, deleted) VALUES (:accountId, :roleId, :deleted)
            ON CONFLICT (account_id, role_id) DO UPDATE SET deleted = EXCLUDED.deleted,
                state_occurred_at = GREATEST(clock_timestamp(), tb_account_role_assignments.state_occurred_at + INTERVAL '1 microsecond')
            RETURNING *
            """.trimIndent(),
        ).bind(
            "roleId",
            roleId,
        ).bind("accountId", accountId).bind("deleted", deleted).mapTo<AccountRoleAssignment>().one()

    override suspend fun findAllForShare(): List<AccountRoleDefinition> = roleDefinitions.find {
        orderBy(AccountRoleDefinition::id)
        forShare()
    }.toList()

    override suspend fun findAllAssignmentsForShare(): List<AccountRoleAssignment> = assignments.find {
        orderBy(AccountRoleAssignment::accountId)
        orderBy(AccountRoleAssignment::roleId)
        forShare()
    }.toList()
}
