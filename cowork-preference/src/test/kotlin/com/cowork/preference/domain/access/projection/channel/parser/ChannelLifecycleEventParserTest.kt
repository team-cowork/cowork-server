package com.cowork.preference.domain.access.projection.channel.parser

import com.cowork.preference.domain.access.projection.channel.model.ChannelLifecycleRecordDecision
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.vaxcer.web.json.KotlinxJsonCodec
import java.math.BigInteger

private fun json(vararg overrides: Pair<String, Any?>): String {
    val fields = mutableMapOf<String, Any?>(
        "eventType" to "UPDATED",
        "channelId" to 7,
        "teamId" to 42,
        "occurredAt" to "2026-10-13T01:00:00Z",
        "isPrivate" to true,
        "type" to "VOICE",
        "archived" to true,
    )
    overrides.forEach { (key, value) -> if (value == null) fields.remove(key) else fields[key] = value }
    return KotlinxJsonCodec().write(fields).decodeToString()
}

class ChannelLifecycleEventParserTest :
    DescribeSpec({
        describe("ChannelLifecycleEventParser 객체의") {
            context("비공개 여부, 유형, 보관 여부가 있는 이벤트이면") {
                it("세 값을 그대로 해석한다") {
                    val event = ChannelLifecycleEventParser.parse("7", json())
                        .shouldBeInstanceOf<ChannelLifecycleRecordDecision.Apply>().event

                    event.isPrivate shouldBe true
                    event.channelType shouldBe "VOICE"
                    event.archived shouldBe true
                }
            }

            context("isPrivate가 없거나 boolean이 아니면") {
                it("잘못된 레코드로 격리한다") {
                    listOf(json("isPrivate" to null), json("isPrivate" to "true")).forEach { value ->
                        ChannelLifecycleEventParser.parse("7", value)
                            .shouldBeInstanceOf<ChannelLifecycleRecordDecision.Quarantine>()
                    }
                }
            }

            context("채널 ID를 검사할 때") {
                it("Long 범위의 양의 정수만 허용한다") {
                    val maxId = Long.MAX_VALUE
                    ChannelLifecycleEventParser.parse(maxId.toString(), json("channelId" to maxId))
                        .shouldBeInstanceOf<ChannelLifecycleRecordDecision.Apply>().event.channelId shouldBe maxId

                    val invalidIds = listOf("7", 7.0, BigInteger.valueOf(maxId) + BigInteger.ONE)
                    invalidIds.forEach { id ->
                        ChannelLifecycleEventParser.parse("7", json("channelId" to id))
                            .shouldBeInstanceOf<ChannelLifecycleRecordDecision.Quarantine>()
                            .reason shouldBe "channelId must be an integer"
                    }
                }
            }

            context("초기 역할 정책이 배열이면") {
                it("권한 설정이 누락되지 않도록 이벤트를 격리한다") {
                    ChannelLifecycleEventParser.parse("7", json("initialRolePolicySeed" to emptyList<Any>()))
                        .shouldBeInstanceOf<ChannelLifecycleRecordDecision.Quarantine>()
                }
            }

            context("archived가 없거나 boolean이 아니면") {
                it("활성 채널로 추측하지 않고 잘못된 레코드로 격리한다") {
                    listOf(json("archived" to null), json("archived" to "false")).forEach { value ->
                        ChannelLifecycleEventParser.parse("7", value)
                            .shouldBeInstanceOf<ChannelLifecycleRecordDecision.Quarantine>()
                    }
                }
            }

            context("type이 없거나 빈 문자열이면") {
                it("channelType이 있어도 잘못된 레코드로 격리한다") {
                    listOf(json("type" to null, "channelType" to "TEXT"), json("type" to " ")).forEach { value ->
                        ChannelLifecycleEventParser.parse("7", value)
                            .shouldBeInstanceOf<ChannelLifecycleRecordDecision.Quarantine>()
                    }
                }
            }
        }
    })
