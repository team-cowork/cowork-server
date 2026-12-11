package com.cowork.preference.domain.projectrole.service

import com.cowork.preference.domain.projectrole.model.AccountProjectRole
import com.cowork.preference.global.security.RequesterContext

interface QueryProjectMemberRolesService {
    suspend fun execute(projectId: Long, requester: RequesterContext): List<AccountProjectRole>
}
