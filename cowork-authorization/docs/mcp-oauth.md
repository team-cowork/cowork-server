# MCP OAuth 토큰 대상 예외

## 결정

MCP OAuth로 발급한 액세스 JWT의 `aud` 클레임에는 두 값이 들어 있습니다.

- 클라이언트가 인가 요청의 `resource`로 보낸 cowork MCP 서버 주소(`MCP_RESOURCE_URL`)
- `cowork-gateway`

cowork MCP 서버는 받은 액세스 JWT를 그대로 Gateway에 전달해 cowork API를 호출합니다.

## 규격 예외

MCP 인가 규격은 MCP 서버가 받은 토큰을 다른 API에 그대로 전달하는 것(token passthrough)을 금지합니다. cowork는 다음 조건에서만 이 예외를 둡니다.

- cowork MCP 서버와 Gateway는 모두 cowork가 운영합니다.
- 토큰의 `aud`에 두 대상을 명시합니다. Gateway는 `aud`가 있는 에이전트 JWT에 `cowork-gateway`가 없으면 거부합니다.
- 토큰은 `token_use=agent`와 `scope` 클레임을 가지므로 Gateway의 `AgentScopeWebFilter`가 허용 API를 제한합니다.
- MCP 서버와 서명 키를 나누지 않습니다. MCP 서버는 토큰을 만들 수 없고 Gateway 호출 결과로 토큰 유효성을 판단합니다.

## 바꿔야 하는 시점

cowork가 소유하지 않은 MCP 서버를 연결하거나 cowork MCP 서버가 Gateway 외의 API에 토큰을 보내야 하면 이 예외를 없앱니다. 그때는 MCP 서버용 토큰의 `aud`를 MCP 서버로만 한정하고, MCP 서버가 토큰 교환(RFC 8693)으로 Gateway용 토큰을 따로 받게 합니다.
