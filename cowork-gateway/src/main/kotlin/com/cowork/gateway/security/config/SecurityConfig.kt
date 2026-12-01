package com.cowork.gateway.security.config

import com.cowork.gateway.security.agent.AgentScopeWebFilter
import com.cowork.gateway.security.filter.DevOriginCredentialFilter
import com.cowork.gateway.security.jwt.JwtAuthenticationSupport
import com.cowork.gateway.security.jwt.JwtReactiveAuthenticationManager
import com.cowork.gateway.security.jwt.JwtServerAuthenticationConverter
import com.cowork.gateway.security.websocket.WsJwtServerAuthenticationConverter
import com.cowork.gateway.security.websocket.WsOriginFilter
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.cloud.gateway.config.GlobalCorsProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity
import org.springframework.security.config.web.server.SecurityWebFiltersOrder
import org.springframework.security.config.web.server.ServerHttpSecurity
import org.springframework.security.web.server.SecurityWebFilterChain
import org.springframework.security.web.server.authentication.AuthenticationWebFilter
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository
import org.springframework.security.web.server.util.matcher.PathPatternParserServerWebExchangeMatcher
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource
import org.springframework.web.util.pattern.PathPatternParser
import reactor.core.publisher.Mono

@Configuration
@EnableWebFluxSecurity
@EnableConfigurationProperties(JwtProperties::class, WsProperties::class)
class SecurityConfig(
    private val jwtServerAuthenticationConverter: JwtServerAuthenticationConverter,
    private val jwtReactiveAuthenticationManager: JwtReactiveAuthenticationManager,
    private val jwtAuthenticationSupport: JwtAuthenticationSupport,
    private val wsProperties: WsProperties,
    private val globalCorsProperties: GlobalCorsProperties,
) {

    /**
     * `/ws` 하위 전체 전용 보안 체인. 브라우저의 WebSocket 핸드셰이크는 커스텀 `Authorization`
     * 헤더를 실을 수 없어 쿠키 기반 인증(`WsJwtServerAuthenticationConverter`)과
     * Origin 검사(`WsOriginFilter`)가 이 경로에만 필요하다. 별도 체인으로 분리해
     * 기본 체인과 그 컨버터가 이 예외를 몰라도 되게 한다.
     * 모듈별 웹소켓은 `/ws/{module}`(예: `/ws/chat`) 하위로 두어 이 체인을 그대로 재사용한다.
     */
    @Bean
    @Order(1)
    fun wsSecurityWebFilterChain(http: ServerHttpSecurity): SecurityWebFilterChain {
        val jwtFilter = AuthenticationWebFilter(jwtReactiveAuthenticationManager).apply {
            setServerAuthenticationConverter(WsJwtServerAuthenticationConverter(jwtAuthenticationSupport))
            setSecurityContextRepository(NoOpServerSecurityContextRepository.getInstance())
        }

        return http
            .securityMatcher(PathPatternParserServerWebExchangeMatcher("/ws/**"))
            .csrf { it.disable() }
            .httpBasic { it.disable() }
            .formLogin { it.disable() }
            .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
            .authorizeExchange { it.anyExchange().permitAll() }
            .addFilterAt(jwtFilter, SecurityWebFiltersOrder.AUTHENTICATION)
            .addFilterAt(WsOriginFilter(wsProperties), SecurityWebFiltersOrder.FIRST)
            .build()
    }

    @Bean
    @Order(2)
    fun securityWebFilterChain(http: ServerHttpSecurity): SecurityWebFilterChain {
        val webhookPosts = PathPatternParserServerWebExchangeMatcher(
            PathPatternParser().apply { isCaseSensitive = false }.parse("/api/chat/chat/webhooks/**"),
            HttpMethod.POST,
        )
        val jwtFilter = AuthenticationWebFilter(jwtReactiveAuthenticationManager).apply {
            setServerAuthenticationConverter(jwtServerAuthenticationConverter)
            setSecurityContextRepository(NoOpServerSecurityContextRepository.getInstance())
        }

        return http
            // 전역 CORS는 라우팅 단계에서만 적용되므로 인증 전에 같은 정책을 적용한다.
            // 그래야 컨트롤러 경로와 401 응답에도 CORS 헤더가 붙는다.
            .cors { cors ->
                cors.configurationSource(
                    UrlBasedCorsConfigurationSource().apply {
                        setCorsConfigurations(globalCorsProperties.corsConfigurations)
                    },
                )
            }
            .csrf { it.disable() }
            .httpBasic { it.disable() }
            .formLogin { it.disable() }
            .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
            .exceptionHandling { exceptions ->
                exceptions.authenticationEntryPoint { exchange, _ ->
                    exchange.response.statusCode = HttpStatus.UNAUTHORIZED
                    exchange.response.setComplete()
                }
            }
            .authorizeExchange { exchanges ->
                exchanges
                    .pathMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                    // 만료된 세션도 브라우저의 WebSocket 쿠키를 지울 수 있어야 한다.
                    .pathMatchers(HttpMethod.DELETE, "/api/auth/ws-cookie").permitAll()
                    .pathMatchers(
                        HttpMethod.POST,
                        DevOriginCredentialFilter.DEV_SIGNIN_PATH,
                        "/api/authorization/auth/authorize",
                        "/api/authorization/auth/callback",
                        "/api/authorization/auth/refresh",
                        // 에이전트 토큰 원문을 X-Cowork-Agent-Token 헤더로 받아 검증하므로 Cowork JWT가 없다.
                        "/api/authorization/auth/agent-tokens/exchange",
                        // MCP 클라이언트는 PKCE 인가 코드나 갱신 토큰으로 인증한다.
                        "/api/authorization/oauth/token",
                    ).permitAll()
                    // MCP 클라이언트가 Cowork JWT 없이 브라우저로 인가를 시작한다.
                    .pathMatchers(
                        HttpMethod.GET,
                        "/.well-known/oauth-authorization-server",
                        "/api/authorization/oauth/authorize",
                    ).permitAll()
                    // 파일 요청은 S3 서명으로 인증하고 공개 아이콘은 익명 읽기를 허용한다.
                    .pathMatchers(HttpMethod.GET, "/api/storage/**").permitAll()
                    .pathMatchers(HttpMethod.HEAD, "/api/storage/**").permitAll()
                    .pathMatchers(HttpMethod.PUT, "/api/storage/**").permitAll()
                    .pathMatchers("/actuator/health", "/actuator/health/**").permitAll()
                    // The Envoy expose listener scrapes metrics over loopback; nginx reaches the alloc address.
                    .pathMatchers("/actuator", "/actuator/**").access { _, context ->
                        val loopback = context.exchange.request.remoteAddress?.address?.isLoopbackAddress == true
                        Mono.just(AuthorizationDecision(loopback))
                    }
                    // The handler itself accepts only a direct loopback connection inside the allocation.
                    .pathMatchers(HttpMethod.GET, "/internal/deployment-state").permitAll()
                    .pathMatchers("/api/health").permitAll()
                    // 가입 전에도 약관과 라이선스를 읽을 수 있어야 한다.
                    .pathMatchers(HttpMethod.GET, "/api/legal/**").permitAll()
                    // 2026-11-13 UTC: Link checkers and uptime monitors often probe with HEAD.
                    // WebFlux serves HEAD with the GET handler, but authorization runs first.
                    .pathMatchers(HttpMethod.HEAD, "/api/legal/**").permitAll()
                    .pathMatchers(
                        HttpMethod.GET,
                        "/api/chat/health",
                        "/api/authorization/health",
                        "/api/voice/health",
                        "/api/github/health",
                        "/api/user/health",
                        "/api/team/health",
                        "/api/project/health",
                        "/api/channel/health",
                        "/api/roadmap/health",
                        "/api/notification/health",
                        "/api/preference/health",
                        "/api/applet/health",
                    ).permitAll()
                    .pathMatchers("/fallback").permitAll()
                    .pathMatchers("/swagger-ui.html", "/swagger-ui/**", "/webjars/**").permitAll()
                    .pathMatchers("/v3/api-docs/**").permitAll()
                    .pathMatchers(HttpMethod.GET, "/api/chat/asyncapi.json").permitAll()
                    .pathMatchers(HttpMethod.POST, "/api/voice/voice/webhook").permitAll()
                    // 수신 웹훅의 공개/보안 모드는 Chat의 Preference projection으로 검증한다.
                    .pathMatchers(HttpMethod.POST, "/api/chat/chat/webhooks/*/*/messages").permitAll()
                    // Express의 대소문자 무시 라우팅으로 서명 검증을 우회하지 못하게 한다.
                    .matchers(webhookPosts).denyAll()
                    // GitHub webhook은 cowork-github가 X-Hub-Signature-256으로 검증하고, setup 콜백은 GitHub가 브라우저를
                    // 리다이렉트하므로 Cowork JWT가 없다. 콜백의 state 서명은 cowork-team이 검증한다
                    .pathMatchers(HttpMethod.POST, "/api/github/github/webhooks").permitAll()
                    .pathMatchers(HttpMethod.GET, "/api/github/github/setup").permitAll()
                    // DataGSM webhook은 Cowork JWT가 아닌 HMAC 서명으로 인증하므로 Gateway JWT 검증을 우회한다
                    .pathMatchers(HttpMethod.POST, "/api/authorization/events/datagsm").permitAll()
                    // OAuth provider가 사용자 브라우저를 리다이렉트하는 콜백이므로 Cowork JWT 없음
                    .pathMatchers(HttpMethod.GET, "/api/channel/channels/oauth/callback/**").permitAll()
                    .anyExchange().authenticated()
            }
            .addFilterAt(jwtFilter, SecurityWebFiltersOrder.AUTHENTICATION)
            .addFilterAfter(AgentScopeWebFilter(), SecurityWebFiltersOrder.AUTHENTICATION)
            .build()
    }
}
