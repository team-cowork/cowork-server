package com.cowork.preference.domain.projectrole.presentation.data.response

import com.cowork.preference.domain.projectrole.model.AccountProjectRole
import kotlinx.serialization.Serializable

@Serializable
data class ProjectRoleMemberResponse(val accountId: Long, val roleName: String) {
    companion object {
        fun from(member: AccountProjectRole) = ProjectRoleMemberResponse(member.accountId, member.roleName)
    }
}
