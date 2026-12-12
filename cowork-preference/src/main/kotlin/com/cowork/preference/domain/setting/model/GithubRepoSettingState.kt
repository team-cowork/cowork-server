package com.cowork.preference.domain.setting.model

import tools.jackson.databind.node.ObjectNode
import java.time.Instant

data class GithubRepoSettingState(val repoId: Long, val settings: ObjectNode?, val stateOccurredAt: Instant)
