package com.cowork.preference.domain.setting.service.impl

import com.cowork.preference.domain.access.exception.AccountOwnershipDeniedException
import com.cowork.preference.domain.access.exception.ArchivedChannelException
import com.cowork.preference.domain.access.projection.channel.entity.ChannelLifecycleProjection
import com.cowork.preference.domain.access.service.ChannelAccessGuard
import com.cowork.preference.domain.access.service.TeamMembershipGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.PreferenceSettingsStore
import com.cowork.preference.global.json.emptyJsonObject
import com.cowork.preference.global.security.RequesterContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

class PreferenceAccessServiceTest :
    DescribeSpec({
        val requester = RequesterContext(12)

        describe("설정 서비스의 권한 검사") {
            it("다른 사용자의 계정 설정은 캐시를 읽거나 저장하기 전에 거부한다") {
                val store = mockk<PreferenceSettingsStore>()
                shouldThrow<AccountOwnershipDeniedException> {
                    QueryAccountSettingsServiceImpl(store).execute(13, requester)
                }
                shouldThrow<AccountOwnershipDeniedException> {
                    UpdateAccountSettingsServiceImpl(store).execute(13, requester, emptyJsonObject)
                }
                coVerify(exactly = 0) { store.getSettings(any(), any()) }
                coVerify(exactly = 0) { store.updateSettings(any(), any(), any()) }
            }

            it("팀 설정 변경은 스키마에 있는 키를 기준으로 권한을 판정한다") {
                val store = mockk<PreferenceSettingsStore>()
                val guard = mockk<TeamMembershipGuard>()
                val settings = buildJsonObject {
                    put("nickname_format_enforced", true)
                    put("unknown", true)
                }
                coEvery { guard.requireSettingsManager(24, requester, setOf("nickname_format_enforced")) } returns Unit
                coEvery { store.updateSettings(ResourceType.TEAM, 24, settings) } returns Result.success(settings)

                UpdateTeamSettingsServiceImpl(store, guard).execute(24, requester, settings) shouldBe settings
                coVerify(exactly = 1) { guard.requireSettingsManager(24, requester, setOf("nickname_format_enforced")) }
            }

            it("관리자도 보관된 음성 채널과 텍스트 채널의 설정을 바꿀 수 없다") {
                val store = mockk<PreferenceSettingsStore>()
                val guard = mockk<ChannelAccessGuard>()
                coEvery { guard.requireSettingsManager(41, requester) } returns
                    ChannelLifecycleProjection(41, 24, false, Instant.EPOCH, false, "TEXT", archived = true)
                shouldThrow<ArchivedChannelException> {
                    UpdateTextChannelSettingsServiceImpl(
                        store,
                        guard,
                    ).execute(41, requester, emptyJsonObject)
                }
                shouldThrow<ArchivedChannelException> {
                    UpdateVoiceChannelSettingsServiceImpl(
                        store,
                        guard,
                    ).execute(41, requester, emptyJsonObject)
                }
                coVerify(exactly = 0) { store.updateSettings(any(), any(), any()) }
            }
        }
    })
