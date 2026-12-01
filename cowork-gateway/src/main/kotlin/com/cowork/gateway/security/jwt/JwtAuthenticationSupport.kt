package com.cowork.gateway.security.jwt

import com.cowork.gateway.security.agent.AgentScope
import com.cowork.gateway.security.config.JwtProperties
import io.jsonwebtoken.Claims
import io.jsonwebtoken.JwtException
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.GrantedAuthority
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * JWT 문자열을 검증하고 [Authentication]으로 변환하는 공통 로직.
 * 토큰을 어디서 추출할지(헤더/쿠키 등)는 각 `ServerAuthenticationConverter`가 담당하고,
 * 이 클래스는 "유효한 토큰 문자열이 주어졌을 때 어떻게 파싱할지"만 책임진다.
 */
@Component
class JwtAuthenticationSupport(private val jwtProperties: JwtProperties) {

    private val signingKey by lazy {
        Keys.hmacShaKeyFor(jwtProperties.secret.toByteArray(StandardCharsets.UTF_8))
    }

    fun parse(token: String): Authentication {
        val claims = Jwts.parser()
            .verifyWith(signingKey)
            .build()
            .parseSignedClaims(token)
            .payload

        val auth = UsernamePasswordAuthenticationToken(claims.subject, token, authorities(claims, token))
        auth.details = claims.expiration?.let { mapOf("expiresAt" to it.toInstant().epochSecond.toString()) }
        return auth
    }

    // 용도 claim이 없는 로그인 JWT는 권한 없이 사용자 전체 세션으로 인증한다.
    // 에이전트 JWT는 aud가 생략된 경우에만 대상 검사를 건너뛴다. 빈 aud는 거부한다.
    private fun authorities(claims: Claims, token: String): List<GrantedAuthority> =
        when (claims[AgentScope.TOKEN_USE_CLAIM]) {
            null -> emptyList()

            AgentScope.AGENT_TOKEN_USE -> {
                val validAudience = if (claims.containsKey(Claims.AUDIENCE)) {
                    claims.audience?.contains(AgentScope.GATEWAY_AUDIENCE) == true
                } else {
                    !hasAudienceClaim(token)
                }
                if (!validAudience) {
                    throw JwtException("Agent JWT audience does not include gateway")
                }
                val scopes = AgentScope.parse(claims[AgentScope.SCOPE_CLAIM] as? String)
                    ?: throw JwtException("Agent JWT has a missing or unknown scope")
                listOf(AgentScope.AGENT_AUTHORITY) + scopes.map { it.authority }
            }

            else -> throw JwtException("JWT has an unknown token_use")
        }

    // JJWT removes empty audience values from Claims.
    private fun hasAudienceClaim(token: String): Boolean = try {
        val payload = Base64.getUrlDecoder().decode(token.substringAfter('.').substringBefore('.'))
        objectMapper.readTree(payload).has(Claims.AUDIENCE)
    } catch (e: IllegalArgumentException) {
        throw JwtException("Could not read verified agent JWT payload", e)
    } catch (e: JacksonException) {
        throw JwtException("Could not read verified agent JWT payload", e)
    }

    private companion object {
        val objectMapper = ObjectMapper()
    }
}
