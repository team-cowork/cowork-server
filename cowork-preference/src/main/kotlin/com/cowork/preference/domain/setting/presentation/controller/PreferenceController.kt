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
import io.vaxcer.web.annotation.ExceptionHandler
import io.vaxcer.web.annotation.GetMapping
import io.vaxcer.web.annotation.PathVariable
import io.vaxcer.web.annotation.PutMapping
import io.vaxcer.web.annotation.RequestBody
import io.vaxcer.web.annotation.RequestMapping
import io.vaxcer.web.annotation.RequestParam
import io.vaxcer.web.annotation.RestController
import io.vaxcer.web.error.BindingException
import io.vaxcer.web.http.HttpRequest
import io.vaxcer.web.http.HttpStatus
import io.vaxcer.web.http.ResponseEntity
import tools.jackson.databind.node.ObjectNode

@RestController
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
    fun getSettingDefinitions(requester: RequesterContext) = querySettingDefinitionsService.execute()

    @GetMapping("/role-permissions")
    fun getRolePermissions(
        requester: RequesterContext,
        @RequestParam(strict = true) channelType: RolePermissionChannelType?,
        @RequestParam query: String?,
    ) = queryRolePermissionsService.execute(query, channelType)

    @GetMapping("/account/{accountId}")
    suspend fun getAccountSettings(@PathVariable accountId: String, requester: RequesterContext?) =
        getSettings(ResourceType.ACCOUNT, accountId, requester, queryAccountSettingsService::execute)

    @PutMapping("/account/{accountId}")
    suspend fun updateAccountSettings(
        @PathVariable accountId: String,
        requester: RequesterContext?,
        @RequestBody body: ObjectNode?,
    ) = updateSettings(ResourceType.ACCOUNT, accountId, requester, body, updateAccountSettingsService::execute)

    @GetMapping("/team/{id}")
    suspend fun getTeamSettings(@PathVariable("id") teamId: String, requester: RequesterContext?) =
        getSettings(ResourceType.TEAM, teamId, requester, queryTeamSettingsService::execute)

    @PutMapping("/team/{id}")
    suspend fun updateTeamSettings(
        @PathVariable("id") teamId: String,
        requester: RequesterContext?,
        @RequestBody body: ObjectNode?,
    ) = updateSettings(ResourceType.TEAM, teamId, requester, body, updateTeamSettingsService::execute)

    @GetMapping("/project/{projectId}")
    suspend fun getProjectSettings(@PathVariable projectId: String, requester: RequesterContext?) =
        getSettings(ResourceType.PROJECT, projectId, requester, queryProjectSettingsService::execute)

    @PutMapping("/project/{projectId}")
    suspend fun updateProjectSettings(
        @PathVariable projectId: String,
        requester: RequesterContext?,
        @RequestBody body: ObjectNode?,
    ) = updateSettings(ResourceType.PROJECT, projectId, requester, body, updateProjectSettingsService::execute)

    @GetMapping("/voice-channel/{id}")
    suspend fun getVoiceChannelSettings(@PathVariable("id") channelId: String, requester: RequesterContext?) =
        getSettings(ResourceType.VOICE_CHANNEL, channelId, requester, queryVoiceChannelSettingsService::execute)

    @PutMapping("/voice-channel/{id}")
    suspend fun updateVoiceChannelSettings(
        @PathVariable("id") channelId: String,
        requester: RequesterContext?,
        @RequestBody body: ObjectNode?,
    ) = updateSettings(
        ResourceType.VOICE_CHANNEL,
        channelId,
        requester,
        body,
        updateVoiceChannelSettingsService::execute,
    )

    @GetMapping("/text-channel/{id}")
    suspend fun getTextChannelSettings(@PathVariable("id") channelId: String, requester: RequesterContext?) =
        getSettings(ResourceType.TEXT_CHANNEL, channelId, requester, queryTextChannelSettingsService::execute)

    @PutMapping("/text-channel/{id}")
    suspend fun updateTextChannelSettings(
        @PathVariable("id") channelId: String,
        requester: RequesterContext?,
        @RequestBody body: ObjectNode?,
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
        query: suspend (Long, RequesterContext) -> ObjectNode,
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
        body: ObjectNode?,
        update: suspend (Long, RequesterContext, ObjectNode) -> ObjectNode,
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
