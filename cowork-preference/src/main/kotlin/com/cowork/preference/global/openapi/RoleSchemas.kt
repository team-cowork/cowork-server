package com.cowork.preference.global.openapi

import com.cowork.preference.domain.access.permission.RolePermissionGroup
import com.cowork.preference.domain.accountrole.policy.AccountRolePolicy
import com.cowork.preference.domain.projectrole.model.ProjectPermissions
import org.vaxcer.openapi.OpenApiDocument

internal fun OpenApiDocument.configureRoleSchemas() {
    val nameLimits = mapOf("minLength" to 1, "maxLength" to 50)
    val accountPermissions = schemaRef("AccountRolePermissions")
    replace("components", "schemas", "AccountRole", "properties", "permissions", value = accountPermissions)
    schema(
        "AccountRoleRequest",
        schemaObject(
            mapOf("name" to stringSchema + nameLimits, "permissions" to accountPermissions),
            listOf("name", "permissions"),
        ),
    )
    val accountActions = mapOf(
        AccountRolePolicy.CREATE_TEAM to "팀 생성",
        AccountRolePolicy.MANAGE_ROLES to "계정 역할 관리",
        "manage_global_roadmaps" to "글로벌 로드맵과 노드 관리",
        "read_all_team_roadmaps" to "다른 팀의 로드맵과 과제 열람",
        "create_team_assignments" to "팀 과제 출제",
        "update_team_assignment_status" to "팀 과제 상태 변경",
        "delete_team_assignments" to "팀 과제 삭제",
        "manage_chat_search_index" to "채팅 검색 색인 관리",
        "manage_chat_message_quarantine" to "채팅 메시지 격리 관리",
        "view_chat_projections" to "채팅 Kafka 투영 상태 조회",
        "rebuild_chat_projections" to "채팅 Kafka 투영 재구축",
    )
    val accountFlags = permissionFlags(AccountRolePolicy.actions, accountActions, booleanSchema + ("default" to false))
    schema(
        "AccountRolePermissions",
        schemaObject(accountFlags) + schemaDoc("로드맵과 채팅 운영 권한은 기본 역할에 부여할 수 없습니다.") + ("additionalProperties" to false),
    )

    val projectActions = mapOf(
        "read" to "프로젝트 보기",
        "write" to "프로젝트 작업",
        "manage" to "프로젝트 설정 관리",
        "reorder" to "프로젝트 순서 변경",
        "channel_archive" to "프로젝트 채널 보관과 복원",
        "board_read" to "연결된 GitHub Project 보드 보기",
        "board_write" to "GitHub Project 카드 이동. board_read 권한 필요",
    )
    val projectFlags = permissionFlags(ProjectPermissions.ROLE_KEYS, projectActions, booleanSchema)
    schema(
        "ProjectRolePermissions",
        schemaObject(projectFlags) + ("additionalProperties" to false) + schemaDoc(
            "생략한 권한은 팀 역할에서 상속. 지정한 권한은 팀 역할보다 우선하며 여러 역할에서는 true 우선. " +
                "모든 권한은 read 허용 필요. 비공개 프로젝트는 프로젝트 역할의 read 허용 필요. administrator 권한은 제한 우회",
            mapOf("read" to true, "write" to false),
        ),
    )

    val roleName = nameLimits + mapOf("pattern" to "\\S", "examples" to listOf("DEVELOPER"))
    properties("ProjectRole", "roleName" to roleName, "priority" to schemaDoc("권한 판정에 사용하지 않는 우선순위") + ("default" to 0))
    replace(
        "components",
        "schemas",
        "ProjectRole",
        "properties",
        "permissions",
        value = schemaRef("ProjectRolePermissions"),
    )
    schema("ProjectRole", mapOf("required" to listOf("roleName", "priority", "permissions")))
    replace("components", "schemas", "CreateRoleRequest", value = this["components", "schemas", "ProjectRole"])
    schema("CreateRoleRequest", mapOf("required" to listOf("roleName")))

    properties("MemberRole", "accountId" to mapOf("examples" to listOf(1)), "roleName" to roleName)
    schema(
        "AssignRoleRequest",
        schemaObject(mapOf("accountId" to integer64Schema + ("examples" to listOf(1))), listOf("accountId")),
    )

    properties(
        "RolePermissionGroup",
        "key" to mapOf("enum" to RolePermissionGroup.entries.map { it.name }),
        "title" to schemaDoc("권한 그룹 제목", "텍스트 채널"),
        "permissions" to mapOf("items" to schemaRef("RolePermission")),
    )
    properties(
        "RolePermission",
        "key" to schemaDoc("역할과 채널별 역할 권한의 permissions 키", "message_send"),
        "title" to schemaDoc("권한 제목", "메시지 보내기"),
        "description" to schemaDoc("권한 설명", "채널에 메시지를 보낼 수 있습니다."),
        "channelTypes" to schemaDoc("채널별 권한을 지정할 수 있는 채널 종류. 빈 배열이면 팀에만 적용"),
    )
}

internal fun OpenApiDocument.configureEffectivePermissionSchemas() {
    properties(
        "EffectivePermissions",
        "accountId" to schemaDoc("요청자 ID"),
        "scope" to schemaRef("PermissionScope"),
        "evaluatedAt" to schemaDoc("평가 시각"),
        "permissions" to
            schemaDoc(
                "권한 키별 허용 여부. 계정 범위의 create_team은 소속 팀의 팀 역할이 허용해도 true",
                mapOf(
                    "message_read" to true,
                    "message_send" to false,
                ),
            ),
    )
    replace(
        "components",
        "schemas",
        "EffectivePermissions",
        "properties",
        "explanations",
        value = mapOf("type" to "object", "additionalProperties" to schemaRef("PermissionExplanation")) +
            schemaDoc("권한 키별 판정 근거. explain이 true일 때만 포함"),
    )
    properties(
        "PermissionScope",
        "type" to mapOf("enum" to listOf("ACCOUNT", "TEAM", "CHANNEL", "PROJECT")),
        "teamId" to integer64Schema + schemaDoc("팀 ID. 채널과 프로젝트 범위에서는 리소스가 속한 팀"),
        "channelId" to integer64Schema,
        "projectId" to integer64Schema,
        "archived" to booleanSchema + schemaDoc("채널 범위에서만 포함. 보관된 채널은 권한 판정과 별개로 메시지 전송과 채널 설정 수정 같은 쓰기 작업이 거부됨"),
    )
    properties(
        "PermissionExplanation",
        "decidedBy" to
            schemaDoc(
                "최종 판정을 정한 규칙. ACCESS_STATE_PENDING은 저장된 프로젝트 접근 상태가 아직 최신 정책을 반영하지 않았다는 뜻이며 allowed는 저장된 상태를 따름",
            ),
        "sources" to schemaDoc("판정에 쓰인 정책 값"),
    )
    properties(
        "PermissionSource",
        "teamId" to schemaDoc("계정 범위에서 팀 역할 근거가 속한 팀. 다른 범위에서는 null"),
        "roleId" to schemaDoc("프로젝트 역할은 null"),
        "permission" to schemaDoc("정책에 저장된 권한 키. 프로젝트 역할은 project_ 접두사가 없음", "message_send"),
        "value" to schemaDoc("정책 값. null이면 값 없음"),
    )
}

private fun permissionFlags(keys: Set<String>, descriptions: Map<String, String>, field: GatewaySchema) =
    keys.associateWith { key -> descriptions[key]?.let { field + schemaDoc(it) } ?: field }
