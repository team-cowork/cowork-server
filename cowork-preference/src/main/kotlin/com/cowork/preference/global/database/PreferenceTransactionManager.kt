package com.cowork.preference.global.database

import com.cowork.preference.global.outbox.PreferenceOutboxOrdering
import io.r2dbc.spi.Connection
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.vaxcer.core.Component
import org.vaxcer.data.DatabaseClient
import kotlin.time.Duration.Companion.seconds

@Component
class PreferenceTransactionManager(private val databaseClient: DatabaseClient) {
    suspend fun <T> write(block: suspend () -> T): T = databaseClient.transactional {
        PreferenceOutboxOrdering.acquireForWrite(databaseClient)
        block()
    }

    class SnapshotSession internal constructor(
        private val databaseClient: DatabaseClient,
        private val connection: Connection,
    ) {
        suspend fun <T> write(block: suspend () -> T): T = databaseClient.transactional(connection) {
            PreferenceOutboxOrdering.acquireForWrite(databaseClient)
            block()
        }
    }

    /**
     * 한 DB session이 전체 snapshot run 동안 lock을 소유한다. 고정 TTL lease와 달리 긴 page scan도
     * 다른 replica와 겹치지 않으며, process/connection 장애 시 PostgreSQL이 lock을 회수한다.
     */
    suspend fun withProjectionSnapshotLock(block: suspend (SnapshotSession) -> Unit): Boolean =
        databaseClient.withConnection { session ->
            val acquired =
                withContext(NonCancellable) { snapshotLockResult(session, "SELECT pg_try_advisory_lock(:lockId)") }
            if (!acquired) return@withConnection false
            try {
                currentCoroutineContext().ensureActive()
                block(SnapshotSession(databaseClient, session))
                true
            } finally {
                // After a transaction cleanup timeout, vaxcer discards this connection only once the block returns. An unanswered
                // unlock must not block that. PostgreSQL releases the lock with the session. (Claude, 2026-12-31T03:59:17Z)
                withContext(NonCancellable) {
                    val released = withTimeoutOrNull(UNLOCK_TIMEOUT) {
                        snapshotLockResult(session, "SELECT pg_advisory_unlock(:lockId)")
                    }
                    check(released != null) { "Preference projection snapshot unlock timed out" }
                    check(released) { "Preference projection snapshot lock was not owned" }
                }
            }
        }

    private suspend fun snapshotLockResult(session: Connection, sql: String): Boolean =
        databaseClient.sql(session, sql).bind("lockId", PROJECTION_SNAPSHOT_LOCK_ID).mapTo<Boolean>().one()

    private companion object {
        const val PROJECTION_SNAPSHOT_LOCK_ID = 0x434F574F524B5053L
        val UNLOCK_TIMEOUT = 5.seconds
    }
}
