package com.cowork.channel.global.policy

import com.cowork.channel.global.exception.GlobalExceptionHandler
import com.cowork.channel.global.projection.ProjectionReadinessGate
import com.cowork.channel.global.projection.ProjectionStreams
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import team.themoment.sdk.exception.ExpectedException

class TeamAgentAccessTest {

    private val jdbcTemplate = mockk<JdbcTemplate>()
    private val readiness = mockk<ProjectionReadinessGate>()
    private val streams = ProjectionStreams()
    private val access = TeamAgentAccess(jdbcTemplate, readiness, streams)

    @Test
    fun `기존 팀은 허용하고 변경된 차단을 다음 조회에서 적용함`() {
        every { readiness.requireCaughtUp(setOf(streams.teamSetting)) } returns Unit
        every { jdbcTemplate.query(any<String>(), any<RowMapper<Boolean>>(), 10L) } returnsMany
            listOf(emptyList(), listOf(false))

        access.requireAllowed(10L)
        val denied = assertThrows(ExpectedException::class.java) { access.requireAllowed(10L) }
        val response = GlobalExceptionHandler().handleExpectedException(denied)

        assertEquals(HttpStatus.FORBIDDEN, response.statusCode)
        assertEquals(mapOf("reason" to "TEAM_AGENT_ACCESS_DISABLED"), response.body?.data)
    }

    @Test
    fun `동기화되지 않은 상태에서는 정책을 허용하지 않음`() {
        every { readiness.requireCaughtUp(setOf(streams.teamSetting)) } throws
            ExpectedException(HttpStatus.SERVICE_UNAVAILABLE)

        val error = assertThrows(ExpectedException::class.java) { access.isAllowed(10L) }

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.statusCode)
        verify(exactly = 0) { jdbcTemplate.query(any<String>(), any<RowMapper<Boolean>>(), 10L) }
    }
}
