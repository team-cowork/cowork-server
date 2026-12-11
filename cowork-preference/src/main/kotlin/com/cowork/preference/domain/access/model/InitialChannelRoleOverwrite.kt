package com.cowork.preference.domain.access.model

import tools.jackson.databind.node.ObjectNode

data class InitialChannelRoleOverwrite(val roleId: Long, val permissions: ObjectNode)
