package com.cowork.preference.domain.teamrole.command.entity

import tools.jackson.databind.node.ObjectNode

data class ProcessedTeamRoleCommand(
    val operationId: String,
    val actorId: Long,
    val idempotencyKey: String,
    val requestHash: String,
    val commandType: String,
    val teamId: Long,
    val result: ObjectNode,
)
