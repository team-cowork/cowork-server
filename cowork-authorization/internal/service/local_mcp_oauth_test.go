package service

import (
	"context"
	"errors"
	"net/url"
	"strings"
	"testing"
	"time"
)

type localConsentState struct {
	MCPOAuthStateStore
	request OAuthConsentRequest
	grant   OAuthAuthorizationCode
}

func (s *localConsentState) SaveConsentRequest(_ context.Context, _ string, request OAuthConsentRequest, _ time.Duration) error {
	s.request = request
	return nil
}

func (s *localConsentState) TakeAuthorizationCode(context.Context, string) (OAuthAuthorizationCode, error) {
	return s.grant, nil
}

func TestLocalMCPRequestsConsentForGatewayAndLoopback(t *testing.T) {
	for _, tc := range []struct{ redirect, resource, errorCode string }{
		{"http://127.0.0.1:48219/callback", "https://api.example", ""},
		{"https://other.example/callback", "https://api.example", "invalid_request"},
		{"http://127.0.0.1:48219/other", "https://api.example", "invalid_request"},
		{"http://127.0.0.1:48219/callback", "https://api.example/mcp", "invalid_target"},
	} {
		state := &localConsentState{}
		svc := MCPOAuthService{state: state, tokenSvc: &TokenService{}, now: time.Now,
			resource: "https://api.example/", consentURL: "https://web.example/consent"}
		params := url.Values{"response_type": {"code"}, "client_id": {"urn:cowork:mcp:local"},
			"redirect_uri": {tc.redirect}, "resource": {tc.resource}, "code_challenge_method": {"S256"},
			"code_challenge": {strings.Repeat("a", 43)}, "scope": {"chat:read"}, "state": {"nonce"}}
		location, err := svc.Authorize(t.Context(), params)
		if tc.errorCode != "" {
			var protocolError *OAuthError
			if !errors.As(err, &protocolError) || protocolError.Code != tc.errorCode || state.request.ClientID != "" {
				t.Fatalf("redirect=%s resource=%s: got %v", tc.redirect, tc.resource, err)
			}
			continue
		}
		if err != nil || !strings.HasPrefix(location, svc.consentURL+"?request=") ||
			state.request.Resource != svc.resource || state.request.RedirectURI != tc.redirect ||
			state.request.ClientID != params.Get("client_id") || state.request.State != "nonce" {
			t.Fatalf("location=%q request=%+v err=%v", location, state.request, err)
		}
	}
}

func TestRetiredResourceCodeCannotIssueGatewayToken(t *testing.T) {
	state := &localConsentState{grant: OAuthAuthorizationCode{Resource: "https://api.example/mcp",
		ClientID: "example", RedirectURI: "http://127.0.0.1:48219/callback",
		CodeChallenge: "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"}}
	svc := MCPOAuthService{state: state, resource: "https://api.example/"}
	params := url.Values{"grant_type": {"authorization_code"}, "client_id": {"example"}, "code": {"test-code"},
		"redirect_uri": {state.grant.RedirectURI}, "code_verifier": {"dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"}}
	_, err := svc.Token(t.Context(), params)
	var protocolError *OAuthError
	if !errors.As(err, &protocolError) || protocolError.Code != "invalid_target" {
		t.Fatalf("got %v", err)
	}
}
