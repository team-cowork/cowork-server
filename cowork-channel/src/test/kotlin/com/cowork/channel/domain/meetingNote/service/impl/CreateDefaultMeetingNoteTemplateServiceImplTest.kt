package com.cowork.channel.domain.meetingNote.service.impl

import com.cowork.channel.domain.channel.entity.Channel
import com.cowork.channel.domain.channel.entity.ChannelType
import com.cowork.channel.domain.channel.entity.ChannelViewType
import com.cowork.channel.domain.meetingNote.entity.MeetingNoteTemplate
import com.cowork.channel.domain.meetingNote.entity.SectionType
import com.cowork.channel.domain.meetingNote.entity.TemplateSection
import com.cowork.channel.domain.meetingNote.repository.MeetingNoteTemplateRepository
import com.cowork.channel.domain.meetingNote.repository.TemplateSectionRepository
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.mockk.CapturingSlot
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot

class CreateDefaultMeetingNoteTemplateServiceImplTest :
    DescribeSpec({
        lateinit var savedTemplate: CapturingSlot<MeetingNoteTemplate>
        lateinit var savedSections: CapturingSlot<List<TemplateSection>>
        lateinit var service: CreateDefaultMeetingNoteTemplateServiceImpl

        fun channel(name: String = "ch", createdBy: Long = 1L) = Channel(
            id = 1L,
            teamId = 100L,
            name = name,
            type = ChannelType.TEXT,
            viewType = ChannelViewType.MEETING_NOTE,
            description = null,
            isPrivate = false,
            createdBy = createdBy,
        )

        beforeEach {
            savedTemplate = slot()
            savedSections = slot()
            val templateRepository = mockk<MeetingNoteTemplateRepository>()
            val sectionRepository = mockk<TemplateSectionRepository>()
            every { templateRepository.save(capture(savedTemplate)) } answers { firstArg() }
            every { sectionRepository.saveAll(capture(savedSections)) } answers { firstArg() }
            service = CreateDefaultMeetingNoteTemplateServiceImpl(templateRepository, sectionRepository)
        }

        describe("CreateDefaultMeetingNoteTemplateServiceImpl 클래스의 createDefaultTemplate 메서드는") {
            context("짧은 채널 이름으로 기본 템플릿을 생성할 때") {
                it("채널 이름과 생성자를 반영해 활성 템플릿을 저장한다") {
                    val channel = channel(name = "기획 회의", createdBy = 5L)

                    service.createDefaultTemplate(channel)

                    savedTemplate.captured.name shouldBe "기획 회의 - 회의록 템플릿"
                    savedTemplate.captured.isActive shouldBe true
                    savedTemplate.captured.createdBy shouldBe 5L
                    savedSections.captured.size shouldBe 6
                }
            }

            context("채널 이름이 90자인 경우") {
                it("채널 이름 전체와 접미사를 저장한다") {
                    val name = "가".repeat(90)

                    service.createDefaultTemplate(channel(name = name))

                    val templateName = savedTemplate.captured.name
                    templateName shouldBe "$name - 회의록 템플릿"
                    templateName.codePointCount(0, templateName.length) shouldBe 100
                }
            }

            context("채널 이름이 100자인 경우") {
                it("채널 이름을 90자로 줄인 뒤 접미사를 붙인다") {
                    val name = "가".repeat(100)

                    service.createDefaultTemplate(channel(name = name))

                    val templateName = savedTemplate.captured.name
                    templateName shouldBe "${"가".repeat(90)} - 회의록 템플릿"
                    templateName.codePointCount(0, templateName.length) shouldBe 100
                }
            }

            context("채널 이름이 보충 평면 문자 100개로 구성된 경우") {
                it("코드 포인트 단위로 90자를 남긴 뒤 접미사를 붙인다") {
                    val emoji = "\uD83D\uDE00"

                    service.createDefaultTemplate(channel(name = emoji.repeat(100)))

                    val templateName = savedTemplate.captured.name
                    templateName shouldBe "${emoji.repeat(90)} - 회의록 템플릿"
                    templateName.codePointCount(0, templateName.length) shouldBe 100
                }
            }

            context("기본 섹션을 저장할 때") {
                it("정해진 타입과 순서로 섹션 6개를 생성한다") {
                    val channel = channel()

                    service.createDefaultTemplate(channel)

                    savedSections.captured.map { it.type } shouldBe listOf(
                        SectionType.TEXT,
                        SectionType.DATETIME,
                        SectionType.USER_LIST,
                        SectionType.MARKDOWN,
                        SectionType.MARKDOWN,
                        SectionType.DATETIME,
                    )
                }

                it("필수 섹션 4개와 선택 섹션 2개를 생성한다") {
                    val channel = channel()

                    service.createDefaultTemplate(channel)

                    savedSections.captured.count { it.isRequired } shouldBe 4
                    savedSections.captured.count { !it.isRequired } shouldBe 2
                }
            }
        }
    })
