package domain

import (
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"net/netip"
	"slices"
	"strings"
	"testing"
	"time"
)

// RFC 7636 Appendix B.
const (
	rfcVerifier  = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
	rfcChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
)

func TestNormalizeOAuthScopes(t *testing.T) {
	t.Parallel()

	tests := []struct {
		raw     string
		want    []string
		invalid bool
	}{
		{raw: "", want: []string{"chat:read", "chat:write", "workspace:read"}},
		{raw: "   ", want: []string{"chat:read", "chat:write", "workspace:read"}},
		{raw: "workspace:read chat:read  chat:read", want: []string{"chat:read", "workspace:read"}},
		{raw: "chat:write", want: []string{"chat:write"}},
		{raw: "chat:read admin", invalid: true},
		{raw: "Chat:Read", invalid: true},
	}
	for _, test := range tests {
		got, err := NormalizeOAuthScopes(test.raw)
		if test.invalid {
			if !errors.Is(err, ErrInvalidAgentScope) {
				t.Errorf("NormalizeOAuthScopes(%q) error = %v, want ErrInvalidAgentScope", test.raw, err)
			}
			continue
		}
		if err != nil || !slices.Equal(got, test.want) {
			t.Errorf("NormalizeOAuthScopes(%q) = %v, %v, want %v", test.raw, got, err, test.want)
		}
	}
	if !slices.Equal(AgentScopes, []string{"workspace:read", "chat:read", "chat:write"}) {
		t.Fatalf("NormalizeOAuthScopes modified AgentScopes: %v", AgentScopes)
	}
}

func TestNormalizeRefreshScopesRejectsEscalation(t *testing.T) {
	t.Parallel()

	granted := []string{"workspace:read", "chat:read"}
	tests := []struct {
		raw     string
		want    []string
		invalid bool
	}{
		{raw: "", want: []string{"chat:read", "workspace:read"}},
		{raw: "chat:read", want: []string{"chat:read"}},
		{raw: "chat:read chat:read", want: []string{"chat:read"}},
		{raw: "chat:read chat:write", invalid: true},
		{raw: "unknown", invalid: true},
	}
	for _, test := range tests {
		got, err := NormalizeRefreshScopes(test.raw, granted)
		if test.invalid {
			if !errors.Is(err, ErrInvalidAgentScope) {
				t.Errorf("NormalizeRefreshScopes(%q) error = %v, want ErrInvalidAgentScope", test.raw, err)
			}
			continue
		}
		if err != nil || !slices.Equal(got, test.want) {
			t.Errorf("NormalizeRefreshScopes(%q) = %v, %v, want %v", test.raw, got, err, test.want)
		}
	}
}

func TestValidatePKCEChallenge(t *testing.T) {
	t.Parallel()

	tests := []struct {
		challenge, method string
		valid             bool
	}{
		{rfcChallenge, "S256", true},
		{strings.Repeat("a", 128), "S256", true},
		{rfcChallenge, "plain", false},
		{rfcChallenge, "", false},
		{"", "S256", false},
		{strings.Repeat("a", 42), "S256", false},
		{strings.Repeat("a", 129), "S256", false},
		{rfcChallenge[:42] + "=", "S256", false},
		{rfcChallenge[:42] + "+", "S256", false},
	}
	for _, test := range tests {
		if err := ValidatePKCEChallenge(test.challenge, test.method); (err == nil) != test.valid {
			t.Errorf("ValidatePKCEChallenge(%q, %q) error = %v, want valid %v", test.challenge, test.method, err, test.valid)
		}
	}
}

func TestVerifyPKCE(t *testing.T) {
	t.Parallel()

	if !VerifyPKCE(rfcVerifier, rfcChallenge) {
		t.Fatal("VerifyPKCE rejected the RFC 7636 example")
	}
	for _, verifier := range []string{
		"",
		rfcVerifier[:42],
		rfcVerifier + "x",
		strings.Repeat("a", 129),
		strings.Repeat("a", 42) + " ",
	} {
		if VerifyPKCE(verifier, rfcChallenge) {
			t.Errorf("VerifyPKCE(%q) = true, want false", verifier)
		}
	}
	if VerifyPKCE(rfcVerifier, rfcChallenge[:42]+"A") {
		t.Error("VerifyPKCE accepted a different challenge")
	}
	unreserved := strings.Repeat("a.~-_", 9)
	sum := sha256.Sum256([]byte(unreserved))
	if !VerifyPKCE(unreserved, base64.RawURLEncoding.EncodeToString(sum[:])) {
		t.Error("VerifyPKCE rejected a verifier with every unreserved punctuation character")
	}
}

func TestMatchesRegisteredRedirectURI(t *testing.T) {
	t.Parallel()

	registered := []string{
		"https://client.example/callback",
		"http://127.0.0.1:3000/callback",
		"http://localhost/callback?app=1",
		"http://[::1]:8080/cb",
		"cursor://anysphere.cursor-retrieval/oauth/callback",
	}
	tests := []struct {
		requested string
		want      bool
	}{
		{"https://client.example/callback", true},
		{"cursor://anysphere.cursor-retrieval/oauth/callback", true},
		{"http://127.0.0.1:3000/callback", true},
		{"http://127.0.0.1:49152/callback", true},
		{"http://127.0.0.1/callback", true},
		{"http://localhost:51000/callback?app=1", true},
		{"http://[::1]:9999/cb", true},
		{"https://client.example:8443/callback", false},
		{"https://client.example/callback/", false},
		{"https://client.example/callback?x=1", false},
		{"https://client.example/callback#frag", false},
		{"https://user@client.example/callback", false},
		{"http://localhost:3000/callback", false},
		{"http://127.0.0.1:3000/other", false},
		{"http://127.0.0.1:3000/callback?x=1", false},
		{"http://localhost:51000/callback?app=2", false},
		{"http://127.0.0.1:0/callback", false},
		{"http://127.0.0.1:70000/callback", false},
		{"https://127.0.0.1:3000/callback", false},
		{"http://127.0.0.2:3000/callback", false},
		{"", false},
		{"://bad", false},
	}
	for _, test := range tests {
		if got := MatchesRegisteredRedirectURI(test.requested, registered); got != test.want {
			t.Errorf("MatchesRegisteredRedirectURI(%q) = %v, want %v", test.requested, got, test.want)
		}
	}
	if MatchesRegisteredRedirectURI("https://client.example/cb#x", []string{"https://client.example/cb#x"}) {
		t.Error("MatchesRegisteredRedirectURI accepted a fragment")
	}
	if MatchesRegisteredRedirectURI("http://client.example:8080/cb", []string{"http://client.example:9090/cb"}) {
		t.Error("MatchesRegisteredRedirectURI let a non-loopback host vary its port")
	}
	for _, unsafe := range []string{
		"http://client.example/cb",
		"javascript:alert(1)",
		"JAVASCRIPT:alert(1)",
		"data:text/html,<script>alert(1)</script>",
		"file:///etc/passwd",
	} {
		if MatchesRegisteredRedirectURI(unsafe, []string{unsafe}) {
			t.Errorf("MatchesRegisteredRedirectURI accepted unsafe redirect URI %q", unsafe)
		}
	}
}

func TestCanonicalizeResourceURI(t *testing.T) {
	t.Parallel()

	tests := []struct {
		raw, want string
	}{
		{"https://API.Example.com:443/mcp/", "https://api.example.com/mcp"},
		{"https://api.example.com/mcp", "https://api.example.com/mcp"},
		{"HTTPS://api.example.com", "https://api.example.com/"},
		{"https://api.example.com/", "https://api.example.com/"},
		{"https://api.example.com:8443/mcp", "https://api.example.com:8443/mcp"},
		{"http://localhost:80/mcp", "http://localhost/mcp"},
		{"http://127.0.0.1:8080/mcp", "http://127.0.0.1:8080/mcp"},
		{"http://[::1]:8080/mcp", "http://[::1]:8080/mcp"},
		{"http://api.example.com/mcp", ""},
		{"https://api.example.com/mcp#x", ""},
		{"https://api.example.com/mcp?x=1", ""},
		{"https://user@api.example.com/mcp", ""},
		{"/mcp", ""},
		{"ftp://api.example.com/mcp", ""},
		{"", ""},
	}
	for _, test := range tests {
		got, err := CanonicalizeResourceURI(test.raw)
		if test.want == "" {
			if err == nil {
				t.Errorf("CanonicalizeResourceURI(%q) = %q, want error", test.raw, got)
			}
			continue
		}
		if err != nil || got != test.want {
			t.Errorf("CanonicalizeResourceURI(%q) = %q, %v, want %q", test.raw, got, err, test.want)
		}
	}
}

func TestValidateClientIDURL(t *testing.T) {
	t.Parallel()

	tests := []struct {
		raw   string
		valid bool
	}{
		{"https://claude.ai/oauth/claude-code-client-metadata", true},
		{"https://client.example:8443/metadata.json", true},
		{"https://8.8.8.8/client.json", true},
		{"http://client.example/client.json", false},
		{"https://client.example", false},
		{"https://client.example/", false},
		{"https://client.example/a/../b", false},
		{"https://client.example/./b", false},
		{"https://user:pw@client.example/c", false},
		{"https://client.example/c#frag", false},
		{"https://localhost/c", false},
		{"https://app.localhost/c", false},
		{"https://printer.local/c", false},
		{"https://db.service.internal/c", false},
		{"https://127.0.0.1/c", false},
		{"https://10.0.0.1/c", false},
		{"https://169.254.169.254/latest/meta-data", false},
		{"https://100.64.0.1/c", false},
		{"https://[::1]/c", false},
		{"https://[fe80::1]/c", false},
		{"https://[::ffff:127.0.0.1]/c", false},
		{"https://client.example/" + strings.Repeat("a", 512), false},
		{"", false},
	}
	for _, test := range tests {
		if _, err := ValidateClientIDURL(test.raw); (err == nil) != test.valid {
			t.Errorf("ValidateClientIDURL(%q) error = %v, want valid %v", test.raw, err, test.valid)
		}
	}
}

func TestIsPublicIP(t *testing.T) {
	t.Parallel()

	tests := map[string]bool{
		"8.8.8.8":              true,
		"93.184.216.34":        true,
		"2606:4700:4700::1111": true,
		"127.0.0.1":            false,
		"10.1.2.3":             false,
		"172.16.0.1":           false,
		"192.168.1.1":          false,
		"169.254.169.254":      false,
		"100.64.0.1":           false,
		"100.127.255.255":      false,
		"192.0.0.8":            false,
		"192.0.2.1":            false,
		"198.18.0.1":           false,
		"198.51.100.1":         false,
		"203.0.113.1":          false,
		"240.0.0.1":            false,
		"255.255.255.255":      false,
		"0.0.0.0":              false,
		"0.1.2.3":              false,
		"::ffff:0.1.2.3":       false,
		"224.0.0.1":            false,
		"::1":                  false,
		"::":                   false,
		"fe80::1":              false,
		"fc00::1":              false,
		"ff02::1":              false,
		"::ffff:127.0.0.1":     false,
		"::ffff:10.0.0.1":      false,
		"::ffff:8.8.8.8":       true,
		"64:ff9b::a00:1":       false,
		"100::1":               false,
		"2001:db8::1":          false,
	}
	for raw, want := range tests {
		if got := IsPublicIP(netip.MustParseAddr(raw)); got != want {
			t.Errorf("IsPublicIP(%s) = %v, want %v", raw, got, want)
		}
	}
}

func TestRotationScopes(t *testing.T) {
	t.Parallel()

	now := time.Date(2026, time.December, 1, 0, 0, 0, 0, time.UTC)
	past := now.Add(-time.Minute)
	consent := OAuthConsent{ID: 1, ClientID: "https://client.example/c", Scopes: "chat:read workspace:read"}
	active := OAuthRefreshToken{
		ConsentID: 1, Scopes: "chat:read workspace:read", Resource: "https://api.example.com/mcp", ExpiresAt: now.Add(time.Hour),
	}
	narrowedConsent := consent
	narrowedConsent.Scopes = "chat:read"
	disjointConsent := consent
	disjointConsent.Scopes = "chat:write"
	revokedConsent := consent
	revokedConsent.RevokedAt = &past
	replaced, revoked, expired := active, active, active
	replaced.ReplacedAt = &past
	revoked.RevokedAt = &past
	expired.ExpiresAt = now

	tests := []struct {
		name     string
		token    OAuthRefreshToken
		consent  OAuthConsent
		clientID string
		resource string
		scope    string
		want     []string
		wantErr  error
	}{
		{name: "keep scopes", token: active, consent: consent, clientID: consent.ClientID, want: []string{"chat:read", "workspace:read"}},
		{name: "narrow scopes", token: active, consent: consent, clientID: consent.ClientID, scope: "chat:read", want: []string{"chat:read"}},
		{name: "narrowed by consent", token: active, consent: narrowedConsent, clientID: consent.ClientID, want: []string{"chat:read"}},
		{name: "removed scope requested", token: active, consent: narrowedConsent, clientID: consent.ClientID, scope: "workspace:read", wantErr: ErrInvalidAgentScope},
		{name: "no overlapping consent scopes", token: active, consent: disjointConsent, clientID: consent.ClientID, wantErr: ErrOAuthInvalidGrant},
		{name: "same resource", token: active, consent: consent, clientID: consent.ClientID, resource: "https://API.example.com/mcp/", want: []string{"chat:read", "workspace:read"}},
		{name: "other client", token: replaced, consent: consent, clientID: "https://evil.example/c", wantErr: ErrOAuthInvalidGrant},
		{name: "reused", token: replaced, consent: consent, clientID: consent.ClientID, wantErr: ErrOAuthRefreshTokenReused},
		{name: "revoked token", token: revoked, consent: consent, clientID: consent.ClientID, wantErr: ErrOAuthInvalidGrant},
		{name: "revoked consent", token: active, consent: revokedConsent, clientID: consent.ClientID, wantErr: ErrOAuthInvalidGrant},
		{name: "expired", token: expired, consent: consent, clientID: consent.ClientID, wantErr: ErrOAuthInvalidGrant},
		{name: "other resource", token: active, consent: consent, clientID: consent.ClientID, resource: "https://other.example/mcp", wantErr: ErrOAuthInvalidTarget},
		{name: "escalated scope", token: active, consent: consent, clientID: consent.ClientID, scope: "chat:write", wantErr: ErrInvalidAgentScope},
	}
	for _, test := range tests {
		got, err := test.token.RotationScopes(test.consent, test.clientID, test.resource, test.scope, now)
		if !errors.Is(err, test.wantErr) || !slices.Equal(got, test.want) {
			t.Errorf("%s: RotationScopes() = %v, %v, want %v, %v", test.name, got, err, test.want, test.wantErr)
		}
	}
}
