package com.cowork.channel.domain.meetingNote.service.impl

import com.cowork.channel.domain.channel.entity.Channel
import com.cowork.channel.domain.meetingNote.entity.MeetingNoteTemplate
import com.cowork.channel.domain.meetingNote.entity.SectionType
import com.cowork.channel.domain.meetingNote.entity.TemplateSection
import com.cowork.channel.domain.meetingNote.repository.MeetingNoteTemplateRepository
import com.cowork.channel.domain.meetingNote.repository.TemplateSectionRepository
import com.cowork.channel.domain.meetingNote.service.CreateDefaultMeetingNoteTemplateService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** `tb_meeting_note_templates.name`의 `VARCHAR` 한도다. MySQL과 같이 코드 포인트 단위로 센다. */
private const val TEMPLATE_NAME_MAX_LENGTH = 100
private const val TEMPLATE_NAME_SUFFIX = " - 회의록 템플릿"

@Service
@Transactional
class CreateDefaultMeetingNoteTemplateServiceImpl(
    private val meetingNoteTemplateRepository: MeetingNoteTemplateRepository,
    private val templateSectionRepository: TemplateSectionRepository,
) : CreateDefaultMeetingNoteTemplateService {

    private data class DefaultSectionDef(
        val title: String,
        val type: SectionType,
        val placeholder: String,
        val isRequired: Boolean,
    )

    private val defaultSections = listOf(
        DefaultSectionDef("회의 제목", SectionType.TEXT, "회의 제목을 입력하세요", true),
        DefaultSectionDef("일시 / 장소", SectionType.DATETIME, "2024-01-01 14:00 / 대회의실", true),
        DefaultSectionDef("참석자", SectionType.USER_LIST, "홍길동, 김철수, ...", true),
        DefaultSectionDef("안건", SectionType.MARKDOWN, "논의할 주제를 입력하세요", true),
        DefaultSectionDef("결정사항", SectionType.MARKDOWN, "합의된 내용을 입력하세요", false),
        DefaultSectionDef("다음 회의 일정", SectionType.DATETIME, "다음 회의 일정을 입력하세요", false),
    )

    override fun createDefaultTemplate(channel: Channel) {
        val template = meetingNoteTemplateRepository.save(
            MeetingNoteTemplate(
                channelId = channel.id,
                name = defaultTemplateName(channel.name),
                isActive = true,
                createdBy = channel.createdBy,
            ),
        )
        templateSectionRepository.saveAll(
            defaultSections.map { def ->
                TemplateSection(
                    templateId = template.id,
                    title = def.title,
                    type = def.type,
                    placeholder = def.placeholder,
                    isRequired = def.isRequired,
                )
            },
        )
    }

    /** 채널 이름은 100자까지 허용되므로, 접미사를 붙여도 템플릿 이름 한도를 넘지 않도록 채널 이름을 자른다. */
    private fun defaultTemplateName(channelName: String): String {
        val maxChannelNameLength =
            TEMPLATE_NAME_MAX_LENGTH - TEMPLATE_NAME_SUFFIX.codePointCount(0, TEMPLATE_NAME_SUFFIX.length)
        val name = if (channelName.codePointCount(0, channelName.length) > maxChannelNameLength) {
            channelName.substring(0, channelName.offsetByCodePoints(0, maxChannelNameLength))
        } else {
            channelName
        }
        return name + TEMPLATE_NAME_SUFFIX
    }
}
