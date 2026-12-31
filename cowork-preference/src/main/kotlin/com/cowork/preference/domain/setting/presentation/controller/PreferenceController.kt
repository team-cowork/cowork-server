package com.cowork.preference.domain.setting.presentation.controller

import com.cowork.preference.domain.access.exception.ArchivedChannelException
import com.cowork.preference.domain.access.permission.RolePermissionChannelType
import com.cowork.preference.domain.access.presentation.auditAuthorizationFailure
import com.cowork.preference.domain.access.presentation.authorizationStatus
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.service.QueryAccountSettingsService
import com.cowork.preference.domain.setting.service.QueryProjectSettingsService
import com.cowork.preference.domain.setting.service.QueryRolePermissionsService
import com.cowork.preference.domain.setting.service.QuerySettingDefinitionsService
import com.cowork.preference.domain.setting.service.QueryTeamSettingsService
import com.cowork.preference.domain.setting.service.QueryTextChannelSettingsService
import com.cowork.preference.domain.setting.service.QueryVoiceChannelSettingsService
import com.cowork.preference.domain.setting.service.UpdateAccountSettingsService
import com.cowork.preference.domain.setting.service.UpdateProjectSettingsService
import com.cowork.preference.domain.setting.service.UpdateTeamSettingsService
import com.cowork.preference.domain.setting.service.UpdateTextChannelSettingsService
import com.cowork.preference.domain.setting.service.UpdateVoiceChannelSettingsService
import com.cowork.preference.global.coroutine.runCatchingCancellable
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject
import org.vaxcer.openapi.ApiOperation
import org.vaxcer.openapi.ApiResponse
import org.vaxcer.openapi.Schema
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.ExceptionHandler
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.PutMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.ResponseEntity

@Controller
@RequestMapping("/preferences")
class PreferenceController(
    private val queryAccountSettingsService: QueryAccountSettingsService,
    private val updateAccountSettingsService: UpdateAccountSettingsService,
    private val queryTeamSettingsService: QueryTeamSettingsService,
    private val updateTeamSettingsService: UpdateTeamSettingsService,
    private val queryProjectSettingsService: QueryProjectSettingsService,
    private val updateProjectSettingsService: UpdateProjectSettingsService,
    private val queryVoiceChannelSettingsService: QueryVoiceChannelSettingsService,
    private val updateVoiceChannelSettingsService: UpdateVoiceChannelSettingsService,
    private val queryTextChannelSettingsService: QueryTextChannelSettingsService,
    private val updateTextChannelSettingsService: UpdateTextChannelSettingsService,
    private val querySettingDefinitionsService: QuerySettingDefinitionsService,
    private val queryRolePermissionsService: QueryRolePermissionsService,
) {

    @GetMapping("/definitions")
    @ApiOperation(summary = "일반 설정 항목 목록 조회", description = "리소스별 설정 항목", tags = ["preference"])
    @ApiResponse(status = 200, description = "리소스별 설정 항목 목록", inferReturnType = true)
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 503, description = "서비스를 일시적으로 사용할 수 없음")
    fun getSettingDefinitions(requester: RequesterContext) = querySettingDefinitionsService.execute()

    @GetMapping("/role-permissions")
    @ApiOperation(summary = "역할 권한 목록 조회", description = "배열 순서가 화면 표시 순서", tags = ["preference"])
    @ApiResponse(status = 200, description = "그룹별 역할 권한 목록", inferReturnType = true)
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 429, description = "요청 한도 초과")
    @ApiResponse(status = 503, description = "서비스를 일시적으로 사용할 수 없음")
    fun getRolePermissions(
        requester: RequesterContext,
        @Schema(description = "검색어. 앞뒤 공백을 지우고 대소문자를 무시해 권한 제목·설명·키와 그룹 제목에서 찾음. 그룹 제목이 일치하면 그룹의 권한을 모두 반환")
        @RequestParam query: String?,
        @Schema(description = "이 채널 종류에 적용되는 권한(`channelTypes`에 값이 있는 권한)만 반환")
        @RequestParam(strict = true) channelType: RolePermissionChannelType?,
    ) = queryRolePermissionsService.execute(query, channelType)

    @GetMapping("/account/{id}")
    @ApiOperation(summary = "계정 설정 조회", description = "본인 계정만 조회 가능", tags = ["preference"])
    @ApiResponse(status = 200, description = "계정 설정", ref = "#/components/schemas/AccountSettings")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    suspend fun getAccountSettings(@PathVariable("id") accountId: String, requester: RequesterContext?) =
        getSettings(ResourceType.ACCOUNT, accountId, requester, queryAccountSettingsService::execute)

    @PutMapping("/account/{id}")
    @ApiOperation(
        summary = "계정 설정 수정",
        description = "본인 계정만 수정 가능. 생략한 항목은 유지하고 지원하지 않는 키는 무시",
        tags = ["preference"],
        requestBodyRef = "#/components/schemas/AccountSettings",
    )
    @ApiResponse(status = 200, description = "계정 설정 수정 결과", ref = "#/components/schemas/AccountSettings")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    suspend fun updateAccountSettings(
        @PathVariable("id") accountId: String,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
    ) = updateSettings(ResourceType.ACCOUNT, accountId, requester, body, updateAccountSettingsService::execute)

    @GetMapping("/team/{id}")
    @ApiOperation(summary = "팀 설정 조회", description = "팀 멤버만 조회 가능", tags = ["preference"])
    @ApiResponse(status = 200, description = "팀 설정", ref = "#/components/schemas/TeamSettings")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun getTeamSettings(@PathVariable("id") teamId: String, requester: RequesterContext?) =
        getSettings(ResourceType.TEAM, teamId, requester, queryTeamSettingsService::execute)

    @PutMapping("/team/{id}")
    @ApiOperation(
        summary = "팀 설정 수정",
        description = "manage_team 권한 필요. 닉네임 형식만 수정하면 manage_nickname_format 권한으로 허용. 생략한 항목은 유지하고 지원하지 않는 키는 무시",
        tags = ["preference"],
        requestBodyRef = "#/components/schemas/TeamSettings",
    )
    @ApiResponse(status = 200, description = "팀 설정 수정 결과", ref = "#/components/schemas/TeamSettings")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun updateTeamSettings(
        @PathVariable("id") teamId: String,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
    ) = updateSettings(ResourceType.TEAM, teamId, requester, body, updateTeamSettingsService::execute)

    @GetMapping("/project/{id}")
    @ApiOperation(summary = "프로젝트 설정 조회", description = "팀 멤버의 프로젝트 read 권한 필요. 지원하는 일반 설정 없음", tags = ["preference"])
    @ApiResponse(status = 200, description = "프로젝트 설정", type = JsonObject::class)
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun getProjectSettings(@PathVariable("id") projectId: String, requester: RequesterContext?) =
        getSettings(ResourceType.PROJECT, projectId, requester, queryProjectSettingsService::execute)

    @PutMapping("/project/{id}")
    @ApiOperation(summary = "프로젝트 설정 수정", description = "팀 멤버의 프로젝트 manage 권한 필요. 지원하는 일반 설정 없음", tags = ["preference"])
    @ApiResponse(status = 200, description = "프로젝트 설정 수정 결과", type = JsonObject::class)
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun updateProjectSettings(
        @PathVariable("id") projectId: String,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
    ) = updateSettings(ResourceType.PROJECT, projectId, requester, body, updateProjectSettingsService::execute)

    @GetMapping("/voice-channel/{id}")
    @ApiOperation(
        summary = "음성 채널 설정 조회",
        description = "팀 멤버의 message_read 또는 voice_connect 권한 필요. DM은 참여자만 조회 가능",
        tags = ["preference"],
    )
    @ApiResponse(status = 200, description = "음성 채널 설정", ref = "#/components/schemas/VoiceChannelSettings")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun getVoiceChannelSettings(@PathVariable("id") channelId: String, requester: RequesterContext?) =
        getSettings(ResourceType.VOICE_CHANNEL, channelId, requester, queryVoiceChannelSettingsService::execute)

    @PutMapping("/voice-channel/{id}")
    @ApiOperation(
        summary = "음성 채널 설정 수정",
        description = "채널 접근과 channel_manage 권한 필요. 생략한 항목은 유지하고 지원하지 않는 키는 무시. 보관된 채널은 수정 불가",
        tags = ["preference"],
        requestBodyRef = "#/components/schemas/VoiceChannelSettings",
    )
    @ApiResponse(status = 200, description = "음성 채널 설정 수정 결과", ref = "#/components/schemas/VoiceChannelSettings")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 409, description = "보관된 채널은 수정할 수 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun updateVoiceChannelSettings(
        @PathVariable("id") channelId: String,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
    ) = updateSettings(
        ResourceType.VOICE_CHANNEL,
        channelId,
        requester,
        body,
        updateVoiceChannelSettingsService::execute,
    )

    @GetMapping("/text-channel/{id}")
    @ApiOperation(
        summary = "텍스트 채널 설정 조회",
        description = "팀 멤버의 message_read 또는 voice_connect 권한 필요. DM은 참여자만 조회 가능",
        tags = ["preference"],
    )
    @ApiResponse(status = 200, description = "텍스트 채널 설정", ref = "#/components/schemas/TextChannelSettings")
    @ApiResponse(status = 400, description = "잘못된 요청")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun getTextChannelSettings(@PathVariable("id") channelId: String, requester: RequesterContext?) =
        getSettings(ResourceType.TEXT_CHANNEL, channelId, requester, queryTextChannelSettingsService::execute)

    @PutMapping("/text-channel/{id}")
    @ApiOperation(
        summary = "텍스트 채널 설정 수정",
        description = "채널 접근과 channel_manage 권한 필요. 생략한 항목은 유지하고 지원하지 않는 키는 무시. 웹훅은 전용 API로 관리. 보관된 채널은 수정 불가",
        tags = ["preference"],
        requestBodyRef = "#/components/schemas/TextChannelSettings",
    )
    @ApiResponse(status = 200, description = "텍스트 채널 설정 수정 결과", ref = "#/components/schemas/TextChannelSettings")
    @ApiResponse(status = 400, description = "잘못된 요청 또는 webhook 키 사용")
    @ApiResponse(status = 401, description = "액세스 토큰이 없거나 유효하지 않음")
    @ApiResponse(status = 403, description = "접근 권한 없음")
    @ApiResponse(status = 409, description = "보관된 채널은 수정할 수 없음")
    @ApiResponse(status = 500, description = "서버 오류")
    @ApiResponse(status = 503, description = "권한 정보 동기화 중")
    suspend fun updateTextChannelSettings(
        @PathVariable("id") channelId: String,
        requester: RequesterContext?,
        @RequestBody body: JsonObject?,
    ) = updateSettings(ResourceType.TEXT_CHANNEL, channelId, requester, body, updateTextChannelSettingsService::execute)

    @ExceptionHandler(BindingException::class)
    fun handleBindingFailure(request: HttpRequest): ResponseEntity<Map<String, String>> {
        val requester = RequesterContext.from(request)
        val message = if (requester == null) "Missing or invalid requester headers" else "Invalid channelType"
        return ResponseEntity.status(HttpStatus.BAD_REQUEST, errorBody(message))
    }

    private suspend fun getSettings(
        resourceType: ResourceType,
        rawId: String,
        requester: RequesterContext?,
        query: suspend (Long, RequesterContext) -> JsonObject,
    ): ResponseEntity<Any> {
        val resourceId = rawId.toLongOrNull()
        if (resourceId == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST, errorBody("Invalid resource id"))
        }
        requester
            ?: return ResponseEntity.status(HttpStatus.BAD_REQUEST, errorBody("Missing or invalid requester headers"))
        return runCatchingCancellable {
            query(resourceId, requester)
        }
            .fold(onSuccess = {
                ResponseEntity.ok(it)
            }, onFailure = { e -> respondFailure(e, 500, resourceType, resourceId, requester) })
    }

    private suspend fun updateSettings(
        resourceType: ResourceType,
        rawId: String,
        requester: RequesterContext?,
        body: JsonObject?,
        update: suspend (Long, RequesterContext, JsonObject) -> JsonObject,
    ): ResponseEntity<Any> {
        val resourceId = rawId.toLongOrNull()
        if (resourceId == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST, errorBody("Invalid resource id"))
        }
        requester
            ?: return ResponseEntity.status(HttpStatus.BAD_REQUEST, errorBody("Missing or invalid requester headers"))
        if (body == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST, errorBody("Invalid JSON body"))
        }
        return runCatchingCancellable {
            update(resourceId, requester, body)
        }
            .fold(onSuccess = {
                ResponseEntity.ok(it)
            }, onFailure = { e ->
                val fallback = when (e) {
                    is IllegalArgumentException -> 400
                    is ArchivedChannelException -> 409
                    else -> 500
                }
                respondFailure(e, fallback, resourceType, resourceId, requester)
            })
    }

    private fun respondFailure(
        e: Throwable,
        fallbackStatus: Int,
        resourceType: ResourceType,
        resourceId: Long,
        requester: RequesterContext,
    ): ResponseEntity<Any> {
        val authorizationStatus = authorizationStatus(e)
        if (authorizationStatus != null) {
            auditAuthorizationFailure(logger(), authorizationStatus, requester.userId, resourceType.name, resourceId)
        }
        val status = authorizationStatus ?: fallbackStatus
        if (status == 500) logger().error("Failed {} setting operation", resourceType, e)
        val message = if (status == 500) "설정을 처리할 수 없습니다." else e.message
        return ResponseEntity.status(HttpStatus.valueOf(status), errorBody(message))
    }

    private fun errorBody(message: String?) = mapOf("error" to (message ?: "Internal server error"))
}
