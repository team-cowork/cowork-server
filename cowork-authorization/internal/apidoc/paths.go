package apidoc

import "github.com/getkin/kin-openapi/openapi3"

func paths() *openapi3.Paths {
	paths := openapi3.NewPaths()
	paths.Set("/auth/dev-signin", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary: "고정 개발 계정 로그인", Tags: []string{"auth"},
		Description: "Gateway가 개발 자격증명을 검증하면 계정의 아이디와 비밀번호로 토큰을 발급합니다.",
		Parameters: openapi3.Parameters{
			{Value: openapi3.NewHeaderParameter("X-Dev-Credential").WithRequired(true).WithSchema(openapi3.NewStringSchema())},
		},
		RequestBody: &openapi3.RequestBodyRef{Value: openapi3.NewRequestBody().WithRequired(true).WithJSONSchema(
			openapi3.NewObjectSchema().WithProperty("id", openapi3.NewStringSchema()).WithProperty("password", &openapi3.Schema{Type: &openapi3.Types{"string"}, Format: "password", WriteOnly: true}).WithRequired([]string{"id", "password"}))},
		Responses: openapi3.NewResponses(
			openapi3.WithName("200", cookieResponse("토큰 발급 완료", "github_com_cowork_authorization_internal_apidoc.Success-github_com_cowork_authorization_internal_service_TokenPair", "WebSocket 인증 쿠키")),
			openapi3.WithName("400", jsonResponse("잘못된 요청", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("아이디 또는 비밀번호 오류", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("403", jsonResponse("개발 자격증명 오류", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("415", jsonResponse("지원하지 않는 본문 형식", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인증 서비스 사용 불가", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/auth/authorize", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "로그인 시작",
		Description: "등록된 콜백 URL로 GitHub 로그인을 시작합니다. GitHub가 설정되지 않은 환경에서는 400을 반환합니다. 반환된 authorization_url로 이동하고 쿠키를 유지한 채 /auth/callback에 GitHub 콜백을 전달합니다. 콜백이 202를 반환하면 그 응답의 authorization_url로 이동해 DataGSM 인증을 마치고, 202 응답의 쿠키를 유지한 채 DataGSM 콜백을 /auth/callback에 다시 전달합니다. 시도는 10분 뒤 만료됩니다.",
		Tags:        []string{"auth"},
		RequestBody: &openapi3.RequestBodyRef{Value: &openapi3.RequestBody{
			Description: "등록된 콜백 URL",
			Required:    true,
			Content: openapi3.Content{
				"application/json": &openapi3.MediaType{Schema: schemaRef("internal_handler.LoginStartRequest")},
			},
		}},
		Responses: openapi3.NewResponses(
			openapi3.WithName("200", cookieResponse("인증 URL 발급 성공", "github_com_cowork_authorization_internal_apidoc.Success-internal_handler_LoginStartResponse", "일회성 로그인 세션 쿠키(Secure, HttpOnly)")),
			openapi3.WithName("400", jsonResponse("등록되지 않은 콜백, 사용할 수 없는 공급자 또는 잘못된 요청", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("403", jsonResponse("허용하지 않은 출처", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("로그인 시도 저장 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/auth/link/authorize", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "외부 계정 연결 시작",
		Description: "현재 cowork 계정에 GitHub 계정이나 DataGSM 학생 정보를 연결합니다. 반환된 authorization_url로 이동하고 쿠키를 유지한 채 /auth/link/callback에 콜백을 전달합니다. 시도는 시작한 사용자만 완료할 수 있고 10분 뒤 만료됩니다.",
		Tags:        []string{"auth"},
		Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
		RequestBody: &openapi3.RequestBodyRef{Value: &openapi3.RequestBody{
			Required: true,
			Content: openapi3.Content{
				"application/json": &openapi3.MediaType{Schema: schemaRef("internal_handler.LinkStartRequest")},
			},
		}},
		Responses: openapi3.NewResponses(
			openapi3.WithName("200", cookieResponse("인증 URL 발급 성공", "github_com_cowork_authorization_internal_apidoc.Success-internal_handler_LoginStartResponse", "일회성 연결 세션 쿠키")),
			openapi3.WithName("400", jsonResponse("등록되지 않은 콜백, 연결할 수 없는 공급자 또는 잘못된 요청", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("인증 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("403", jsonResponse("허용하지 않은 출처", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("연결 시도 저장 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/auth/link/callback", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "외부 계정 연결 완료",
		Description: "연결 시작 때 받은 쿠키와 콜백의 state, code 또는 error를 전달합니다. 연결해도 세션은 바뀌지 않습니다. 공통 프로필도 바뀌지 않지만, GitHub를 연결하면 GitHub 아이디를 GitHub가 확인한 값으로 바꿉니다. DataGSM을 연결하면 DataGSM에서 조회한 학생 정보가 추가됩니다. 이후 학생 정보는 DataGSM 학생 정보 변경 이벤트로 갱신됩니다. 다른 계정에 연결된 외부 계정이나 DataGSM 학생 ID, 같은 공급자가 이미 연결된 계정, 학생 정보가 이미 있는 계정에는 연결할 수 없습니다.",
		Tags:        []string{"auth"},
		Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
		RequestBody: &openapi3.RequestBodyRef{Value: &openapi3.RequestBody{
			Required: true,
			Content: openapi3.Content{
				"application/json": &openapi3.MediaType{Schema: schemaRef("internal_handler.LinkCallbackRequest")},
			},
		}},
		Responses: openapi3.NewResponses(
			openapi3.WithName("204", openapi3.NewResponse().WithDescription("연결 완료. 응답 본문은 없습니다.")),
			openapi3.WithName("400", jsonResponse("필수 요청 값이 없거나 형식이 잘못됨", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("인증 실패 또는 다른 사용자가 시작한 연결 시도", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("409", jsonResponse("이미 연결된 외부 계정", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/auth/callback", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "인가 코드로 토큰 발급",
		Description: "각 단계에서 받은 쿠키와 공급자의 콜백을 한 번씩 전달합니다. GitHub가 확인한 gsm.hs.kr 이메일이 있고 DataGSM이 연결되지 않았으면 202 응답의 authorization_url로 이동한 뒤 DataGSM 콜백을 이 경로로 전달합니다. 두 인증을 같은 계정에 연결하면 토큰을 발급합니다. GitHub와 DataGSM이 서로 다른 cowork 계정에 연결되어 있으면 409를 반환합니다.",
		Tags:        []string{"auth"},
		RequestBody: &openapi3.RequestBodyRef{Value: &openapi3.RequestBody{
			Description: "공급자 콜백",
			Required:    true,
			Content: openapi3.Content{
				"application/json": &openapi3.MediaType{Schema: schemaRef("internal_handler.LoginCallbackRequest")},
			},
		}},
		Responses: openapi3.NewResponses(
			openapi3.WithName("200", cookieResponse("새 토큰 쌍", "github_com_cowork_authorization_internal_apidoc.Success-github_com_cowork_authorization_internal_service_TokenPair", "WebSocket 인증 쿠키(cowork_ws_token, Path=/ws)")),
			openapi3.WithName("202", cookieResponse("DataGSM 학생 인증 필요", "internal_handler.AcceptedLoginStartResponse", "DataGSM 콜백에 필요한 일회성 로그인 쿠키")),
			openapi3.WithName("400", jsonResponse("필수 요청 값이 없거나 형식이 잘못됨", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("인가 코드 검증 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("409", jsonResponse("기존 계정과 충돌", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/auth/refresh", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "액세스 토큰 갱신",
		Description: "리프레시 토큰을 교환해 새 액세스 토큰과 새 리프레시 토큰을 받습니다.",
		Tags:        []string{"auth"},
		RequestBody: &openapi3.RequestBodyRef{Value: &openapi3.RequestBody{
			Description: "리프레시 토큰",
			Required:    true,
			Content: openapi3.Content{
				"application/json": &openapi3.MediaType{Schema: &openapi3.SchemaRef{Value: &openapi3.Schema{Properties: openapi3.Schemas{
					"refresh_token": &openapi3.SchemaRef{Value: &openapi3.Schema{Type: &openapi3.Types{"string"}}},
				},
					Title: "body",
					Type:  &openapi3.Types{"object"}}}},
			},
		}},
		Responses: openapi3.NewResponses(
			openapi3.WithName("200", cookieResponse("새 토큰 쌍", "github_com_cowork_authorization_internal_apidoc.Success-github_com_cowork_authorization_internal_service_TokenPair", "WebSocket 인증 쿠키(cowork_ws_token, Path=/ws)")),
			openapi3.WithName("400", jsonResponse("필수 요청 값이 없거나 형식이 잘못됨", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("유효하지 않거나 만료된 리프레시 토큰", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/auth/signout", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "로그아웃",
		Description: "리프레시 토큰을 무효화하고 WebSocket 인증 쿠키를 삭제합니다.",
		Tags:        []string{"auth"},
		Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
		RequestBody: &openapi3.RequestBodyRef{Value: &openapi3.RequestBody{
			Description: "리프레시 토큰",
			Required:    true,
			Content: openapi3.Content{
				"application/json": &openapi3.MediaType{Schema: &openapi3.SchemaRef{Value: &openapi3.Schema{Properties: openapi3.Schemas{
					"refresh_token": &openapi3.SchemaRef{Value: &openapi3.Schema{Type: &openapi3.Types{"string"}}},
				},
					Title: "body",
					Type:  &openapi3.Types{"object"}}}},
			},
		}},
		Responses: openapi3.NewResponses(
			openapi3.WithName("204", openapi3.NewResponse().WithDescription("로그아웃 완료. 응답 본문은 없습니다.")),
			openapi3.WithName("400", jsonResponse("필수 요청 값이 없거나 형식이 잘못됨", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("인증 실패 또는 유효하지 않은 리프레시 토큰", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/auth/agent-tokens", &openapi3.PathItem{
		Post: &openapi3.Operation{
			Summary:     "에이전트 토큰 발급",
			Description: "AI 코딩 에이전트에 줄 토큰을 발급합니다. 토큰 원문은 이 응답에서만 반환합니다. 로그인 액세스 토큰으로만 호출할 수 있습니다.",
			Tags:        []string{"agent-tokens"},
			Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
			RequestBody: &openapi3.RequestBodyRef{Value: &openapi3.RequestBody{
				Required: true,
				Content: openapi3.Content{
					"application/json": &openapi3.MediaType{Schema: schemaRef("internal_handler.CreateAgentTokenRequest")},
				},
			}},
			Responses: openapi3.NewResponses(
				openapi3.WithName("200", jsonResponse("발급 성공", "github_com_cowork_authorization_internal_apidoc.Success-github_com_cowork_authorization_internal_service_IssuedAgentToken")),
				openapi3.WithName("400", jsonResponse("이름, scope 또는 유효기간이 잘못되었거나 사용 중인 토큰이 이미 20개임", "github_com_cowork_authorization_internal_apidoc.Error")),
				openapi3.WithName("401", jsonResponse("인증 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
				openapi3.WithName("403", jsonResponse("에이전트 토큰으로 호출함", "github_com_cowork_authorization_internal_apidoc.Error")),
				openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
				openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
			),
		},
		Get: &openapi3.Operation{
			Summary:     "에이전트 토큰 목록",
			Description: "내가 발급한 토큰을 최근 발급 순으로 반환합니다. 폐기한 토큰도 포함합니다. 토큰 원문은 반환하지 않습니다.",
			Tags:        []string{"agent-tokens"},
			Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
			Responses: openapi3.NewResponses(
				openapi3.WithName("200", jsonResponse("조회 성공", "github_com_cowork_authorization_internal_apidoc.Success-github_com_cowork_authorization_internal_service_AgentTokenInfoList")),
				openapi3.WithName("401", jsonResponse("인증 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
				openapi3.WithName("403", jsonResponse("에이전트 토큰으로 호출함", "github_com_cowork_authorization_internal_apidoc.Error")),
				openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
				openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
			),
		},
	})
	paths.Set("/auth/agent-tokens/{id}", &openapi3.PathItem{Delete: &openapi3.Operation{
		Summary:     "에이전트 토큰 폐기",
		Description: "폐기한 토큰은 더 이상 교환할 수 없습니다. 이미 교환한 액세스 토큰은 만료될 때까지 유효합니다.",
		Tags:        []string{"agent-tokens"},
		Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
		Parameters: openapi3.Parameters{
			{Value: openapi3.NewPathParameter("id").WithSchema(openapi3.NewInt64Schema().WithMin(1))},
		},
		Responses: openapi3.NewResponses(
			openapi3.WithName("204", openapi3.NewResponse().WithDescription("폐기 완료. 응답 본문은 없습니다.")),
			openapi3.WithName("400", jsonResponse("잘못된 토큰 ID", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("인증 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("403", jsonResponse("에이전트 토큰으로 호출함", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("404", jsonResponse("내 토큰이 아니거나 이미 폐기한 토큰", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/auth/agent-tokens/exchange", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "에이전트 토큰 교환",
		Description: "에이전트 토큰을 액세스 토큰으로 교환합니다. 받은 액세스 토큰은 토큰의 scope에 허용된 API만 호출할 수 있고 에이전트 토큰의 만료 시각을 넘지 않습니다. 토큰은 X-Cowork-Agent-Token 헤더로 보내고 Authorization 헤더와 본문 없이 호출합니다. 같은 토큰의 반복 요청은 토큰마다 따로 제한합니다.",
		Tags:        []string{"agent-tokens"},
		Parameters: openapi3.Parameters{
			{Value: &openapi3.Parameter{
				In:          "header",
				Name:        "X-Cowork-Agent-Token",
				Description: "발급 응답의 토큰 원문",
				Required:    true,
				Schema:      &openapi3.SchemaRef{Value: &openapi3.Schema{Type: &openapi3.Types{"string"}, Format: "password"}},
			}},
		},
		Responses: openapi3.NewResponses(
			openapi3.WithName("200", jsonResponse("교환 성공", "github_com_cowork_authorization_internal_apidoc.Success-github_com_cowork_authorization_internal_service_AgentAccessToken")),
			openapi3.WithName("400", jsonResponse("X-Cowork-Agent-Token 헤더 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("유효하지 않거나 만료되었거나 폐기한 토큰", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/.well-known/oauth-authorization-server", &openapi3.PathItem{
		Servers: openapi3.Servers{{URL: "/", Description: "Gateway"}},
		Get: &openapi3.Operation{
			Summary:     "MCP 인가 서버 메타데이터",
			Description: "RFC 8414 형식의 인가 서버 메타데이터를 반환합니다. Gateway 응답 형식으로 감싸지 않습니다.",
			Tags:        []string{"mcp-oauth"},
			Responses: openapi3.NewResponses(
				openapi3.WithName("200", jsonResponse("메타데이터", "internal_service.OAuthServerMetadata")),
			),
		},
	})
	paths.Set("/oauth/authorize", &openapi3.PathItem{Get: &openapi3.Operation{
		Summary:     "MCP 클라이언트 인가 시작",
		Description: "요청을 검증해 10분 동안 저장하고 동의 화면 주소에 request 파라미터로 요청 ID를 붙여 리다이렉트합니다. 로컬 MCP의 client_id는 urn:cowork:mcp:local이고 redirect_uri는 http://127.0.0.1/callback입니다. 그 밖의 클라이언트는 HTTPS 메타데이터 문서에 등록된 주소를 사용합니다. 루프백 HTTP redirect_uri는 포트만 달라도 허용합니다. scope를 생략하면 허용 scope 전부를 요청합니다. 검증에 실패하면 redirect_uri로 보내지 않고 400 오류를 반환합니다. 응답은 Gateway 응답 형식으로 감싸지 않습니다.",
		Tags:        []string{"mcp-oauth"},
		Parameters: openapi3.Parameters{
			{Value: openapi3.NewQueryParameter("response_type").WithRequired(true).WithSchema(openapi3.NewStringSchema().WithEnum("code"))},
			{Value: openapi3.NewQueryParameter("client_id").WithRequired(true).WithSchema(openapi3.NewStringSchema().WithFormat("uri").WithMaxLength(512))},
			{Value: openapi3.NewQueryParameter("redirect_uri").WithRequired(true).WithSchema(openapi3.NewStringSchema().WithFormat("uri"))},
			{Value: openapi3.NewQueryParameter("code_challenge").WithRequired(true).WithSchema(openapi3.NewStringSchema().WithMinLength(43).WithMaxLength(128).WithPattern("^[A-Za-z0-9_-]+$"))},
			{Value: openapi3.NewQueryParameter("code_challenge_method").WithRequired(true).WithSchema(openapi3.NewStringSchema().WithEnum("S256"))},
			{Value: &openapi3.Parameter{In: "query", Name: "resource", Required: true, Description: "cowork 게이트웨이의 공개 원본 주소", Schema: &openapi3.SchemaRef{Value: openapi3.NewStringSchema().WithFormat("uri")}}},
			{Value: &openapi3.Parameter{In: "query", Name: "scope", Description: "공백으로 구분한 scope 목록", Schema: &openapi3.SchemaRef{Value: openapi3.NewStringSchema()}}},
			{Value: openapi3.NewQueryParameter("state").WithSchema(openapi3.NewStringSchema().WithMaxLength(1024))},
		},
		Responses: openapi3.NewResponses(
			openapi3.WithName("302", &openapi3.Response{
				Description: openapi3.Ptr("동의 화면으로 이동"),
				Headers: openapi3.Headers{"Location": {Value: &openapi3.Header{Parameter: openapi3.Parameter{
					Description: "동의 화면 주소와 request 파라미터",
					Schema:      &openapi3.SchemaRef{Value: openapi3.NewStringSchema().WithFormat("uri")},
				}}}},
			}),
			openapi3.WithName("400", jsonResponse("잘못된 인가 요청", "internal_service.OAuthError")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인가 서버를 일시적으로 사용할 수 없음", "internal_service.OAuthError")),
		),
	}})
	paths.Set("/oauth/token", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "MCP 클라이언트 토큰 발급",
		Description: "authorization_code 또는 refresh_token으로 액세스 토큰과 새 갱신 토큰을 발급합니다. 갱신 토큰은 사용할 때마다 바뀝니다. 이미 바뀐 갱신 토큰이 다시 들어오면 그 동의의 갱신 토큰을 모두 폐기합니다. 응답은 Gateway 응답 형식으로 감싸지 않습니다.",
		Tags:        []string{"mcp-oauth"},
		RequestBody: &openapi3.RequestBodyRef{Value: &openapi3.RequestBody{
			Required: true,
			Content: openapi3.Content{
				"application/x-www-form-urlencoded": &openapi3.MediaType{Schema: schemaRef("internal_service.OAuthTokenRequest")},
			},
		}},
		Responses: openapi3.NewResponses(
			openapi3.WithName("200", jsonResponse("발급 성공", "internal_service.OAuthTokenResponse")),
			openapi3.WithName("400", jsonResponse("잘못된 요청이거나 유효하지 않은 코드 또는 갱신 토큰", "internal_service.OAuthError")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인가 서버를 일시적으로 사용할 수 없음", "internal_service.OAuthError")),
		),
	}})
	consentRequestID := openapi3.Parameters{{Value: openapi3.NewPathParameter("id").WithSchema(openapi3.NewStringSchema())}}
	paths.Set("/oauth/consent-requests/{id}", &openapi3.PathItem{Get: &openapi3.Operation{
		Summary:     "동의 요청 조회",
		Description: "동의 화면에 표시할 클라이언트와 scope를 반환합니다. 로그인 액세스 토큰으로만 호출할 수 있습니다.",
		Tags:        []string{"mcp-oauth"},
		Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
		Parameters:  consentRequestID,
		Responses:   consentRequestResponses("조회 성공", "github_com_cowork_authorization_internal_apidoc.Success-internal_service_OAuthConsentRequestInfo"),
	}})
	paths.Set("/oauth/consent-requests/{id}/approve", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "동의 요청 승인",
		Description: "같은 클라이언트에 대한 활성 동의가 있으면 갱신합니다. 인가 코드와 state를 붙인 redirect_uri를 반환합니다. 클라이언트는 이 주소를 브라우저로 엽니다. 인가 코드는 2분 동안 한 번만 사용할 수 있습니다.",
		Tags:        []string{"mcp-oauth"},
		Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
		Parameters:  consentRequestID,
		Responses:   consentRequestResponses("승인 완료", "github_com_cowork_authorization_internal_apidoc.Success-internal_handler_OAuthRedirect"),
	}})
	paths.Set("/oauth/consent-requests/{id}/deny", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "동의 요청 거부",
		Description: "error=access_denied와 state를 붙인 redirect_uri를 반환합니다. 클라이언트는 이 주소를 브라우저로 엽니다.",
		Tags:        []string{"mcp-oauth"},
		Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
		Parameters:  consentRequestID,
		Responses:   consentRequestResponses("거부 완료", "github_com_cowork_authorization_internal_apidoc.Success-internal_handler_OAuthRedirect"),
	}})
	paths.Set("/oauth/consents", &openapi3.PathItem{Get: &openapi3.Operation{
		Summary:     "연결된 앱 목록",
		Description: "폐기하지 않은 동의를 최근 동의 순으로 반환합니다.",
		Tags:        []string{"mcp-oauth"},
		Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
		Responses: openapi3.NewResponses(
			openapi3.WithName("200", jsonResponse("조회 성공", "github_com_cowork_authorization_internal_apidoc.Success-internal_service_OAuthConsentInfoList")),
			openapi3.WithName("401", jsonResponse("인증 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("403", jsonResponse("에이전트 토큰으로 호출함", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/oauth/consents/{id}", &openapi3.PathItem{Delete: &openapi3.Operation{
		Summary:     "앱 연결 해제",
		Description: "동의와 그 동의의 갱신 토큰을 모두 폐기합니다. 이미 발급한 액세스 토큰은 만료될 때까지 유효합니다.",
		Tags:        []string{"mcp-oauth"},
		Security:    &openapi3.SecurityRequirements{{"BearerAuth": {}}},
		Parameters: openapi3.Parameters{
			{Value: openapi3.NewPathParameter("id").WithSchema(openapi3.NewInt64Schema().WithMin(1))},
		},
		Responses: openapi3.NewResponses(
			openapi3.WithName("204", openapi3.NewResponse().WithDescription("연결 해제 완료. 응답 본문은 없습니다.")),
			openapi3.WithName("400", jsonResponse("잘못된 동의 ID", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("인증 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("403", jsonResponse("에이전트 토큰으로 호출함", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("404", jsonResponse("내 동의가 아니거나 이미 폐기한 동의", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	paths.Set("/events/datagsm", &openapi3.PathItem{Post: &openapi3.Operation{
		Summary:     "DataGSM 웹훅 접수",
		Description: "서명한 이벤트 본문을 전송합니다(최대 1 MiB). 200은 접수를 뜻하며 학생 정보는 나중에 반영됩니다. 같은 ID와 내용은 중복으로 처리하고 내용이 다르면 충돌로 처리합니다. 발생한 지 30일 이상 지났거나 현재보다 5분을 초과해 앞선 이벤트는 처리하지 않습니다.",
		Tags:        []string{"events"},
		Parameters: openapi3.Parameters{
			{Value: &openapi3.Parameter{
				In:          "header",
				Name:        "X-DataGSM-Signature",
				Description: "sha256=<HMAC-SHA256(secret, body)>",
				Required:    true,
				Schema:      &openapi3.SchemaRef{Value: &openapi3.Schema{Type: &openapi3.Types{"string"}}},
			}},
		},
		RequestBody: &openapi3.RequestBodyRef{Value: &openapi3.RequestBody{
			Description: "이벤트 ID, 종류, RFC 3339 발생 시각 및 데이터. data.old와 data.new는 같은 index로 변경 전후를 짝지으며 학생의 new.object는 비어 있을 수 없습니다.",
			Required:    true,
			Content: openapi3.Content{
				"application/json": &openapi3.MediaType{Schema: &openapi3.SchemaRef{Value: &openapi3.Schema{Properties: openapi3.Schemas{
					"data":      &openapi3.SchemaRef{Value: &openapi3.Schema{Type: &openapi3.Types{"object"}}},
					"event":     &openapi3.SchemaRef{Value: &openapi3.Schema{Type: &openapi3.Types{"string"}}},
					"id":        &openapi3.SchemaRef{Value: &openapi3.Schema{Type: &openapi3.Types{"string"}}},
					"timestamp": &openapi3.SchemaRef{Value: &openapi3.Schema{Type: &openapi3.Types{"string"}}},
				},
					Title: "body",
					Type:  &openapi3.Types{"object"}}}},
			},
		}},
		Responses: openapi3.NewResponses(
			openapi3.WithName("200", jsonResponse("접수 상태: accepted, duplicate 또는 ignored", "github_com_cowork_authorization_internal_apidoc.Success-internal_handler_WebhookReceipt")),
			openapi3.WithName("400", jsonResponse("잘못된 이벤트 형식 또는 발생 시각", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("401", jsonResponse("웹훅 서명 검증 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("409", jsonResponse("같은 이벤트 ID의 내용 불일치", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("413", jsonResponse("본문 크기 제한 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
			openapi3.WithName("503", jsonResponse("웹훅 접수 서비스 사용 불가", "github_com_cowork_authorization_internal_apidoc.Error")),
		),
	}})
	return paths
}

func consentRequestResponses(description, name string) *openapi3.Responses {
	return openapi3.NewResponses(
		openapi3.WithName("200", jsonResponse(description, name)),
		openapi3.WithName("401", jsonResponse("인증 실패", "github_com_cowork_authorization_internal_apidoc.Error")),
		openapi3.WithName("403", jsonResponse("에이전트 토큰으로 호출함", "github_com_cowork_authorization_internal_apidoc.Error")),
		openapi3.WithName("404", jsonResponse("없거나 만료된 동의 요청", "github_com_cowork_authorization_internal_apidoc.Error")),
		openapi3.WithName("409", jsonResponse("이미 승인 또는 거부한 동의 요청", "github_com_cowork_authorization_internal_apidoc.Error")),
		openapi3.WithName("429", jsonResponse("요청 한도 초과", "github_com_cowork_authorization_internal_apidoc.Error")),
		openapi3.WithName("503", jsonResponse("인증 서비스를 일시적으로 사용할 수 없음", "github_com_cowork_authorization_internal_apidoc.Error")),
	)
}

func jsonResponse(description, name string) *openapi3.Response {
	return openapi3.NewResponse().WithDescription(description).WithJSONSchemaRef(schemaRef(name))
}

func cookieResponse(description, name, cookie string) *openapi3.Response {
	response := jsonResponse(description, name)
	response.Headers = openapi3.Headers{
		"Set-Cookie": {Value: &openapi3.Header{Parameter: openapi3.Parameter{
			Description: cookie,
			Schema:      &openapi3.SchemaRef{Value: openapi3.NewStringSchema()},
		}}},
	}
	return response
}
