package config

import (
	"testing"
	"time"
)

func TestRegisteredRedirectURIs(t *testing.T) {
	for _, tc := range []struct {
		value string
		valid bool
	}{
		{"https://web.example/api/auth/callback,http://localhost:3000/api/auth/callback,http://localhost:19420/callback,cowork://oauth/callback", true},
		{" , https://web.example/api/auth/callback, ,cowork://oauth/callback, ", true},
		{" , , ", false},
		{"", false}, {"http://web.example/callback", false}, {"https://user:secret@web.example/callback", false}, {"https://web.example/callback#fragment", false}, {"javascript:alert(1)", false},
	} {
		_, err := parseRedirectURIs("UNIT_REDIRECT_URIS", tc.value)
		if (err == nil) != tc.valid {
			t.Fatalf("valid=%v err=%v", tc.valid, err)
		}
	}
}

func TestGitHubLoginRequiresCompleteConfiguration(t *testing.T) {
	for _, tc := range []struct {
		id, secret, redirects string
		enabled, valid        bool
	}{
		{"", "", "", false, true},
		{"client", "secret", "https://web.example/auth/github/callback", true, true},
		{"client", "", "https://web.example/auth/github/callback", false, false},
		{"", "secret", "", false, false},
		{"client", "secret", "", false, false},
	} {
		t.Setenv("GITHUB_LOGIN_CLIENT_ID", tc.id)
		t.Setenv("GITHUB_LOGIN_CLIENT_SECRET", tc.secret)
		t.Setenv("GITHUB_LOGIN_REDIRECT_URIS", tc.redirects)
		cfg := &AppConfig{}
		err := cfg.loadGitHubLogin()
		if (err == nil) != tc.valid || (len(cfg.GitHubRedirectURIs) > 0) != tc.enabled {
			t.Fatalf("case=%+v redirects=%v err=%v", tc, cfg.GitHubRedirectURIs, err)
		}
	}
}

func TestMCPOAuthConfiguration(t *testing.T) {
	for _, tc := range []struct {
		base, resource, consent             string
		wantBase, wantResource, wantConsent string
		valid                               bool
	}{
		{"", "", "", "", "", "cowork://oauth/consent", true},
		{"https://api.cowork.example/", "", "", "https://api.cowork.example", "https://api.cowork.example/mcp", "cowork://oauth/consent", true},
		{"https://api.cowork.example", "https://MCP.cowork.example:443/mcp/", "https://web.cowork.example/oauth/consent", "https://api.cowork.example", "https://mcp.cowork.example/mcp", "https://web.cowork.example/oauth/consent", true},
		{"http://localhost:8080", "", "http://127.0.0.1:3000/consent", "http://localhost:8080", "http://localhost:8080/mcp", "http://127.0.0.1:3000/consent", true},
		{"http://api.cowork.example", "", "", "", "", "", false},
		{"https://user@api.cowork.example", "", "", "", "", "", false},
		{"https://api.cowork.example?x=1", "", "", "", "", "", false},
		{"https://api.cowork.example#x", "", "", "", "", "", false},
		{"https://api.cowork.example", "http://mcp.cowork.example/mcp", "", "", "", "", false},
		{"https://api.cowork.example", "https://mcp.cowork.example/mcp#x", "", "", "", "", false},
		{"https://api.cowork.example", "", "javascript://oauth/consent", "", "", "", false},
		{"https://api.cowork.example", "", "cowork://oauth/consent?x=1", "", "", "", false},
		{"https://api.cowork.example", "", "cowork:///consent", "", "", "", false},
		{"https://api.cowork.example", "", "http://web.cowork.example/consent", "", "", "", false},
	} {
		t.Setenv("PUBLIC_API_BASE_URL", tc.base)
		t.Setenv("MCP_RESOURCE_URL", tc.resource)
		t.Setenv("OAUTH_CONSENT_URL", tc.consent)
		cfg := &AppConfig{}
		err := cfg.loadMCPOAuth()
		if (err == nil) != tc.valid {
			t.Fatalf("case=%+v err=%v", tc, err)
		}
		if tc.valid && (cfg.PublicAPIBaseURL != tc.wantBase || cfg.MCPResourceURL != tc.wantResource || cfg.OAuthConsentURL != tc.wantConsent) {
			t.Fatalf("case=%+v cfg=%+v", tc, cfg)
		}
	}
}

func TestJWTAgentAccessExpireConfiguration(t *testing.T) {
	for _, tc := range []struct {
		raw   string
		want  time.Duration
		valid bool
	}{
		{"", 10 * time.Minute, true},
		{"5m", 5 * time.Minute, true},
		{"15m", 15 * time.Minute, true},
		{"0s", 0, false},
		{"-5m", 0, false},
		{"invalid", 0, false},
	} {
		got, err := parseJWTAgentAccessExpire(tc.raw)
		if (err == nil) != tc.valid {
			t.Fatalf("raw=%q err=%v want valid=%v", tc.raw, err, tc.valid)
		}
		if tc.valid && got != tc.want {
			t.Fatalf("raw=%q got=%v want=%v", tc.raw, got, tc.want)
		}
	}
}
