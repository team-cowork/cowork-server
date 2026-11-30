package com.cowork.gateway.logging.filter

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.cowork.gateway.logging.config.SdkLoggingProperties
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.maps.shouldContainAll
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.cloud.gateway.filter.GatewayFilterChain
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.web.server.MockServerWebExchange
import reactor.core.publisher.Mono

class AccessLogFilterTest :
    DescribeSpec({
        val filter = AccessLogFilter(SdkLoggingProperties())
        val logger = LoggerFactory.getLogger(AccessLogFilter::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>()

        beforeEach {
            appender.list.clear()
            appender.start()
            logger.addAppender(appender)
        }

        afterEach { logger.detachAppender(appender) }

        describe("AccessLogFilter 클래스의 filter 메서드는") {
            context("인증 필터가 사용자와 팀 헤더를 실은 요청을 기록하면") {
                it("접근 로그에 userId와 teamId MDC를 싣고 기록 뒤 지운다") {
                    val chain = mockk<GatewayFilterChain>()
                    every { chain.filter(any()) } returns Mono.empty()
                    val exchange = MockServerWebExchange.from(
                        MockServerHttpRequest.get("/api/projects")
                            .header("X-User-Id", "42")
                            .header("X-Team-Id", "7"),
                    )

                    filter.filter(exchange, chain).block()

                    appender.list.size shouldBe 1
                    appender.list.single().mdcPropertyMap shouldContainAll mapOf("userId" to "42", "teamId" to "7")
                    MDC.get("userId").shouldBeNull()
                    MDC.get("teamId").shouldBeNull()
                }
            }
        }
    })
