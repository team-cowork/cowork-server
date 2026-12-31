package com.cowork.preference.domain.teamrole.command

import com.cowork.preference.global.messaging.command.model.CommandDecision
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class TeamRoleCommandParserTest {
    @Test
    fun `삭제 명령은 role 생략과 null을 허용하고 문자열은 거부한다`() {
        val payload = buildJsonObject {
            put("operationId", "6964323d-14b3-43c3-9864-21b6d828b686")
            put("idempotencyKey", "delete-role")
            put("requestHash", "a".repeat(64))
            put("commandType", "DELETE")
            put("teamId", 1)
            put("actorId", 2)
            put("roleId", 3)
            put("schemaVersion", TeamRoleCommandParser.SCHEMA_VERSION)
            put("actorMembershipVersion", "2026-08-27T01:00:00Z")
            put("submittedAt", "2026-08-27T01:00:00Z")
        }

        assertInstanceOf(CommandDecision.Apply::class.java, TeamRoleCommandParser.parse("1", payload.toString()))
        val nullRole = JsonObject(payload + ("role" to JsonNull))
        assertInstanceOf(CommandDecision.Apply::class.java, TeamRoleCommandParser.parse("1", nullRole.toString()))
        val invalidRole = JsonObject(payload + ("role" to JsonPrimitive("invalid")))
        val rejected = assertInstanceOf(
            CommandDecision.Reject::class.java,
            TeamRoleCommandParser.parse("1", invalidRole.toString()),
        )
        assertEquals("role must be an object", rejected.reason)
    }
}
