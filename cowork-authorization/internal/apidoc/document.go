// Package apidoc defines the public Gateway API documentation.
package apidoc

import "github.com/getkin/kin-openapi/openapi3"

func Document() *openapi3.T {
	return &openapi3.T{
		OpenAPI: "3.2.1",
		Info: &openapi3.Info{
			Title:       "cowork Authorization API",
			Version:     "20261204.0",
			Description: "GitHub 로그인, DataGSM 학생 정보 연결, cowork 토큰 발급과 갱신을 제공합니다.",
		},
		Servers: openapi3.Servers{{URL: "/api/authorization", Description: "Gateway"}},
		Tags: openapi3.Tags{
			{Name: "auth", Description: "로그인, 외부 계정 연결, 토큰 발급, 갱신, 로그아웃을 처리합니다."},
			{Name: "agent-tokens", Description: "AI 코딩 에이전트 전용 토큰을 발급, 조회, 폐기하고 액세스 토큰으로 교환합니다."},
			{Name: "mcp-oauth", Description: "MCP 클라이언트의 OAuth 인가, 동의 처리, 연결된 앱 관리를 제공합니다."},
			{Name: "events", Description: "DataGSM의 사용자 변경 이벤트를 수신합니다."},
		},
		Components: &openapi3.Components{
			Schemas: schemas(),
			SecuritySchemes: openapi3.SecuritySchemes{
				"BearerAuth": {Value: &openapi3.SecurityScheme{Type: "http", Scheme: "bearer", BearerFormat: "JWT", Description: "cowork 액세스 토큰"}},
			},
		},
		Paths: paths(),
	}
}
