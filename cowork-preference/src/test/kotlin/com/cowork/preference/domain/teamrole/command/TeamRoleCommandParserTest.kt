package com.cowork.preference.domain.teamrole.command

import com.cowork.preference.global.json.jsonMapper
import com.cowork.preference.global.messaging.command.model.CommandDecision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class TeamRoleCommandParserTest {
    @Test
    fun `삭제 명령은 role 생략과 null을 허용하고 문자열은 거부한다`() {
        val payload = jsonMapper.createObjectNode()
            .put("operationId", "6964323d-14b3-43c3-9864-21b6d828b686")
            .put("idempotencyKey", "delete-role")
            .put("requestHash", "a".repeat(64))
            .put("commandType", "DELETE")
            .put("teamId", 1)
            .put("actorId", 2)
            .put("roleId", 3)
            .put("schemaVersion", TeamRoleCommandParser.SCHEMA_VERSION)
            .put("actorMembershipVersion", "2026-08-27T01:00:00Z")
            .put("submittedAt", "2026-08-27T01:00:00Z")

        assertInstanceOf(CommandDecision.Apply::class.java, TeamRoleCommandParser.parse("1", payload.toString()))
        payload.putNull("role")
        assertInstanceOf(CommandDecision.Apply::class.java, TeamRoleCommandParser.parse("1", payload.toString()))
        payload.put("role", "invalid")
        val rejected = assertInstanceOf(
            CommandDecision.Reject::class.java,
            TeamRoleCommandParser.parse("1", payload.toString()),
        )
        assertEquals("role must be an object", rejected.reason)
    }
}
