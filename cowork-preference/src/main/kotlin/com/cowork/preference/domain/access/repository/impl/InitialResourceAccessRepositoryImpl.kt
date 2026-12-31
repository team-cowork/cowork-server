package com.cowork.preference.domain.access.repository.impl

import com.cowork.preference.domain.access.repository.InitialResourceAccessRepository
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient

@Repository
internal class InitialResourceAccessRepositoryImpl(private val databaseClient: DatabaseClient) :
    InitialResourceAccessRepository {
    override suspend fun claim(resourceType: String, resourceId: Long): Boolean = databaseClient.sql(
        "INSERT INTO tb_initial_resource_access_ledger (resource_type, resource_id) VALUES ($1, $2) " +
            "ON CONFLICT DO NOTHING",
    )
        .bind(0, resourceType)
        .bind(1, resourceId)
        .execute() == 1L
}
