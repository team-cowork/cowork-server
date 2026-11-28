package com.cowork.preference.domain.setting.presentation

import com.cowork.preference.domain.access.exception.ArchivedChannelException
import com.cowork.preference.domain.access.exception.ResourceAccessDeniedException
import com.cowork.preference.domain.access.permission.RolePermission
import com.cowork.preference.domain.access.permission.RolePermissionChannelType
import com.cowork.preference.domain.access.presentation.auditAuthorizationFailure
import com.cowork.preference.domain.access.presentation.authorizationStatus
import com.cowork.preference.domain.access.service.AccountOwnershipGuard
import com.cowork.preference.domain.access.service.ChannelAccessGuard
import com.cowork.preference.domain.access.service.ProjectAccessGuard
import com.cowork.preference.domain.access.service.TeamMembershipGuard
import com.cowork.preference.domain.setting.model.ResourceType
import com.cowork.preference.domain.setting.model.SettingSchema
import com.cowork.preference.domain.setting.service.PreferenceService
import com.cowork.preference.global.coroutine.runCatchingCancellable
import com.cowork.preference.global.logging.logger
import com.cowork.preference.global.security.RequesterContext
import io.vertx.core.json.JsonObject
import io.vertx.ext.web.RoutingContext
import io.vertx.kotlin.coroutines.dispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class PreferenceHandler(
    private val service: PreferenceService,
    private val scope: CoroutineScope,
    private val teamMembershipGuard: TeamMembershipGuard,
    private val projectAccessGuard: ProjectAccessGuard,
    private val channelAccessGuard: ChannelAccessGuard,
) {

    fun getSettingDefinitions(ctx: RoutingContext) {
        if (RequesterContext.from(ctx) == null) {
            ctx.response().setStatusCode(400).end(errorBody("Missing or invalid requester headers"))
            return
        }
        ctx.response().setStatusCode(200).putHeader("Content-Type", "application/json")
            .end(SettingSchema.definitions().encode())
    }

    fun getRolePermissions(ctx: RoutingContext) {
        if (RequesterContext.from(ctx) == null) {
            ctx.response().setStatusCode(400).end(errorBody("Missing or invalid requester headers"))
            return
        }
        val channelTypeParam: String? = ctx.queryParams().get("channelType")
        val channelType = RolePermissionChannelType.entries.firstOrNull { it.name == channelTypeParam }
        if (channelTypeParam != null && channelType == null) {
            ctx.response().setStatusCode(400).end(errorBody("Invalid channelType"))
            return
        }
        val query: String? = ctx.queryParams().get("query")
        ctx.response().setStatusCode(200).putHeader("Content-Type", "application/json")
            .end(RolePermission.catalog(query, channelType).encode())
    }

    fun getSettings(resourceType: ResourceType): (RoutingContext) -> Unit = handler@{ ctx ->
        val resourceId = ctx.pathParam("id")?.toLongOrNull()
        if (resourceId == null) {
            ctx.response().setStatusCode(400).end(errorBody("Invalid resource id"))
            return@handler
        }
        val requester = RequesterContext.from(ctx) ?: run {
            ctx.response().setStatusCode(400).end(errorBody("Missing or invalid requester headers"))
            return@handler
        }
        scope.launch(ctx.vertx().dispatcher()) {
            runCatchingCancellable {
                requireReadAccess(resourceType, resourceId, requester)
                service.getSettings(resourceType, resourceId)
            }
                .onSuccess {
                    ctx.response().setStatusCode(200).putHeader("Content-Type", "application/json").end(it.encode())
                }
                .onFailure { e -> respondFailure(ctx, e, 500, resourceType, resourceId, requester) }
        }
    }

    fun updateSettings(resourceType: ResourceType): (RoutingContext) -> Unit = handler@{ ctx ->
        val resourceId = ctx.pathParam("id")?.toLongOrNull()
        if (resourceId == null) {
            ctx.response().setStatusCode(400).end(errorBody("Invalid resource id"))
            return@handler
        }
        val requester = RequesterContext.from(ctx) ?: run {
            ctx.response().setStatusCode(400).end(errorBody("Missing or invalid requester headers"))
            return@handler
        }
        val body = runCatching { ctx.body().asJsonObject() }.getOrNull()
        if (body == null) {
            ctx.response().setStatusCode(400).end(errorBody("Invalid JSON body"))
            return@handler
        }
        scope.launch(ctx.vertx().dispatcher()) {
            runCatchingCancellable {
                requireWriteAccess(resourceType, resourceId, requester, body)
                service.updateSettings(resourceType, resourceId, body).getOrThrow()
            }
                .onSuccess {
                    ctx.response().setStatusCode(200).putHeader("Content-Type", "application/json").end(it.encode())
                }
                .onFailure { e ->
                    val fallback = when (e) {
                        is IllegalArgumentException -> 400
                        is ArchivedChannelException -> 409
                        else -> 500
                    }
                    respondFailure(ctx, e, fallback, resourceType, resourceId, requester)
                }
        }
    }

    /** 공개 라우트에 없는 GITHUB_REPO는 허용 규칙이 없으므로 거부한다. */
    private suspend fun requireReadAccess(resourceType: ResourceType, resourceId: Long, requester: RequesterContext) {
        when (resourceType) {
            ResourceType.ACCOUNT -> AccountOwnershipGuard.requireOwner(resourceId, requester)

            ResourceType.TEAM -> teamMembershipGuard.requireMember(resourceId, requester)

            ResourceType.PROJECT -> projectAccessGuard.requireMember(resourceId, requester)

            ResourceType.VOICE_CHANNEL, ResourceType.TEXT_CHANNEL ->
                channelAccessGuard.requireChannelAccess(resourceId, requester.userId)

            ResourceType.GITHUB_REPO -> throw ResourceAccessDeniedException("지원하지 않는 리소스입니다.")
        }
    }

    private suspend fun requireWriteAccess(
        resourceType: ResourceType,
        resourceId: Long,
        requester: RequesterContext,
        body: JsonObject,
    ) {
        when (resourceType) {
            ResourceType.ACCOUNT -> AccountOwnershipGuard.requireOwner(resourceId, requester)

            ResourceType.TEAM -> teamMembershipGuard.requireSettingsManager(
                resourceId,
                requester,
                SettingSchema.filter(resourceType, body).fieldNames(),
            )

            ResourceType.PROJECT -> projectAccessGuard.requireManager(resourceId, requester)

            ResourceType.VOICE_CHANNEL, ResourceType.TEXT_CHANNEL -> {
                // 보관된 채널은 읽기 전용이므로 설정 변경을 거부한다.
                if (channelAccessGuard.requireSettingsManager(resourceId, requester).archived) {
                    throw ArchivedChannelException()
                }
            }

            ResourceType.GITHUB_REPO -> throw ResourceAccessDeniedException("지원하지 않는 리소스입니다.")
        }
    }

    private fun respondFailure(
        ctx: RoutingContext,
        e: Throwable,
        fallbackStatus: Int,
        resourceType: ResourceType,
        resourceId: Long,
        requester: RequesterContext,
    ) {
        val authorizationStatus = authorizationStatus(e)
        if (authorizationStatus != null) {
            auditAuthorizationFailure(logger(), authorizationStatus, requester.userId, resourceType.name, resourceId)
        }
        val status = authorizationStatus ?: fallbackStatus
        if (status == 500) logger().error("Failed {} setting operation", resourceType, e)
        val message = if (status == 500) "설정을 처리할 수 없습니다." else e.message
        ctx.response().setStatusCode(status).end(errorBody(message))
    }

    private fun errorBody(message: String?) = JsonObject().put("error", message ?: "Internal server error").encode()
}
