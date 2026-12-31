package com.cowork.preference.global.outbox

import org.vaxcer.data.DatabaseClient

object PreferenceOutboxOrdering {
    const val LOCK_ID = 0x434F574F524B5052L

    suspend fun acquireForWrite(client: DatabaseClient) {
        client.sql("SELECT pg_advisory_xact_lock($1)").bind(0, LOCK_ID).execute()
    }
}
