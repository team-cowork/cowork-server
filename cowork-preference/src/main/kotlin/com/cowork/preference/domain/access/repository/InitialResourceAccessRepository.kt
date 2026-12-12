package com.cowork.preference.domain.access.repository

interface InitialResourceAccessRepository {
    /** The caller's transaction also owns the grant, outbox and checkpoint; failures must roll this claim back. */
    suspend fun claim(resourceType: String, resourceId: Long): Boolean
}
