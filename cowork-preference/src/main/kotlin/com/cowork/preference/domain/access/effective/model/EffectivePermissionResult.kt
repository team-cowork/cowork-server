package com.cowork.preference.domain.access.effective.model

import com.cowork.preference.domain.access.permission.PermissionDecision
import java.time.Instant

data class EffectivePermissionResult(
    val accountId: Long,
    val scope: PermissionScope,
    /** 채널과 프로젝트 범위에서는 리소스가 속한 팀이다. */
    val teamId: Long?,
    val evaluatedAt: Instant,
    val decisions: Map<String, PermissionDecision>,
    val explain: Boolean,
    /** 채널 범위에서만 채운다. 보관된 채널은 판정과 별개로 쓰기 작업이 거부된다. */
    val channelArchived: Boolean? = null,
)
