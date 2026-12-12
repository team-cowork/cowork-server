package com.cowork.preference.global.projection.snapshot

import com.cowork.preference.global.json.readJsonObject
import java.time.Instant
import java.util.UUID

object ProjectionSnapshotCompletion {
    fun isReserved(key: String?): Boolean = key?.startsWith(ProjectionSnapshotContract.KEY_PREFIX) == true

    fun violation(
        key: String?,
        payloadValue: String?,
        topic: String,
        partition: Int,
        expectedSource: String,
    ): String? {
        if (key != "${ProjectionSnapshotContract.KEY_PREFIX}$partition") {
            return "projection snapshot marker key does not match its partition"
        }
        val payload = runCatching { readJsonObject(requireNotNull(payloadValue)) }
            .getOrElse { return "projection snapshot marker JSON is invalid: ${it.message}" }
        if (payload.get("eventType")?.stringValue(null) != ProjectionSnapshotContract.EVENT_TYPE) {
            return "projection snapshot marker eventType is invalid"
        }
        if (payload.get("topic")?.stringValue(null) !=
            topic
        ) {
            return "projection snapshot marker topic does not match the record"
        }
        val markerPartition = payload.get("partition")
        if (markerPartition == null || !markerPartition.isIntegralNumber || !markerPartition.canConvertToInt() ||
            markerPartition.intValue() != partition
        ) {
            return "projection snapshot marker partition does not match the record"
        }
        if (runCatching { UUID.fromString(payload.get("snapshotId")?.stringValue(null)) }.isFailure) {
            return "projection snapshot marker snapshotId is invalid"
        }
        if (runCatching { Instant.parse(payload.get("occurredAt")?.stringValue(null)) }.isFailure) {
            return "projection snapshot marker occurredAt is invalid"
        }
        if (payload.get("source")?.stringValue(null) != expectedSource) {
            return "projection snapshot marker source does not match the expected producer: $expectedSource"
        }
        return null
    }
}
