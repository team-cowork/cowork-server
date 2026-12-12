package com.cowork.preference.domain.access.effective.presentation.data.response

import com.cowork.preference.domain.access.effective.model.EffectivePermissionResult
import com.cowork.preference.domain.access.effective.model.PermissionScope
import com.cowork.preference.domain.access.permission.PermissionDecision
import com.fasterxml.jackson.annotation.JsonInclude
import java.time.Instant

data class EffectivePermissionResponse(
    val accountId: Long,
    val scope: Scope,
    val evaluatedAt: Instant,
    val permissions: Map<String, Boolean>,
    @get:JsonInclude(JsonInclude.Include.NON_NULL) val explanations: Map<String, PermissionDecision>?,
) {
    sealed class Scope(val type: String) {
        data object Account : Scope("ACCOUNT")
        class Team(val teamId: Long) : Scope("TEAM")
        class Channel(val teamId: Long?, val channelId: Long, val archived: Boolean?) : Scope("CHANNEL")
        class Project(val teamId: Long?, val projectId: Long) : Scope("PROJECT")
    }

    companion object {
        fun from(result: EffectivePermissionResult) = EffectivePermissionResponse(
            accountId = result.accountId,
            scope = when (val scope = result.scope) {
                PermissionScope.Account -> Scope.Account
                is PermissionScope.Team -> Scope.Team(scope.teamId)
                is PermissionScope.Channel -> Scope.Channel(result.teamId, scope.channelId, result.channelArchived)
                is PermissionScope.Project -> Scope.Project(result.teamId, scope.projectId)
            },
            evaluatedAt = result.evaluatedAt,
            permissions = result.decisions.mapValues { it.value.allowed },
            explanations = result.decisions.takeIf { result.explain },
        )
    }
}
