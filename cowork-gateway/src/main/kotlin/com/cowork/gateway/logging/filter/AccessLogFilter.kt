package com.cowork.gateway.logging.filter

import com.cowork.gateway.logging.config.SdkLoggingProperties
import net.logstash.logback.argument.StructuredArguments.entries
import org.slf4j.MDC
import org.springframework.cloud.gateway.filter.GatewayFilterChain
import org.springframework.cloud.gateway.filter.GlobalFilter
import org.springframework.core.Ordered
import org.springframework.stereotype.Component
import org.springframework.util.AntPathMatcher
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import team.themoment.sdk.logging.logger.logger
import java.util.concurrent.TimeUnit

@Component
class AccessLogFilter(private val sdkLoggingProperties: SdkLoggingProperties) :
    GlobalFilter,
    Ordered {

    private val pathMatcher = AntPathMatcher()

    override fun getOrder(): Int = 0

    override fun filter(exchange: ServerWebExchange, chain: GatewayFilterChain): Mono<Void> {
        val start = System.nanoTime()
        val request = exchange.request
        val path = request.path.value()

        return chain.filter(exchange).doFinally {
            if (isExcludedLogEndpoint(path)) {
                return@doFinally
            }

            val status = exchange.response.statusCode?.value() ?: 0
            val duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            // AuthHeaderMutatingFilter가 바꾼 요청 헤더를 읽고, 다른 요청이 쓰는 스레드에 값이 남지 않게 바로 지운다.
            request.headers.getFirst("X-User-Id")?.let { MDC.put(MDC_USER_ID, it) }
            request.headers.getFirst("X-Team-Id")?.let { MDC.put(MDC_TEAM_ID, it) }
            try {
                logger().info(
                    "{}",
                    entries(
                        mapOf(
                            "method" to request.method.name(),
                            "path" to path,
                            "status" to status,
                            "duration" to duration,
                        ),
                    ),
                )
            } finally {
                MDC.remove(MDC_USER_ID)
                MDC.remove(MDC_TEAM_ID)
            }
        }
    }

    private fun isExcludedLogEndpoint(path: String): Boolean {
        val normalizedPath = path.removeSuffix("/")
        return sdkLoggingProperties.notLoggingUrls.any { pathMatcher.match(it, normalizedPath) }
    }

    companion object {
        private const val MDC_USER_ID = "userId"
        private const val MDC_TEAM_ID = "teamId"
    }
}
