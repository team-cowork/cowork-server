package cowork

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"

	"github.com/modelcontextprotocol/go-sdk/auth"
)

const (
	testIssuer   = "https://cowork.example"
	testResource = testIssuer + "/mcp"
)

func testClaims() map[string]any {
	return map[string]any{"iss": testIssuer, "sub": "1", "aud": []string{testResource, gatewayAudience},
		"exp": 20, "token_use": "agent", "scope": "workspace:read"}
}

func jwt(claims map[string]any) string {
	payload, _ := json.Marshal(claims)
	return "eyJhbGciOiJIUzI1NiJ9." + base64.RawURLEncoding.EncodeToString(payload) + ".signature"
}

func verifierFor(t *testing.T, handler http.HandlerFunc) auth.TokenVerifier {
	t.Helper()
	gateway := httptest.NewServer(handler)
	t.Cleanup(gateway.Close)
	base, _ := url.Parse(gateway.URL)
	return NewTokenVerifier(base, testIssuer, testResource, NewHTTPClient(), func() time.Time { return time.Unix(10, 0) })
}

func TestTokenVerifier_GatewayConfirmsSignature(t *testing.T) {
	token := jwt(testClaims())
	verify := verifierFor(t, func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodHead || r.URL.Path != "/api/team/teams" {
			t.Errorf("unexpected probe %s %s", r.Method, r.URL.Path)
		}
		if r.Header.Get("Authorization") == "Bearer "+token {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		w.WriteHeader(http.StatusUnauthorized)
	})

	info, err := verify(context.Background(), token, nil)
	if err != nil || info.UserID != "1" || requestToken(info) != token || !info.Expiration.Equal(time.Unix(20, 0)) {
		t.Fatalf("valid token: info=%+v err=%v", info, err)
	}
	if _, err := verify(context.Background(), jwt(map[string]any{"forged": true}), nil); !errors.Is(err, auth.ErrInvalidToken) {
		t.Fatalf("forged token: %v", err)
	}
	forged := testClaims()
	forged["scope"] = "chat:write"
	if _, err := verify(context.Background(), jwt(forged), nil); !errors.Is(err, auth.ErrInvalidToken) {
		t.Fatalf("token the gateway rejects: %v", err)
	}
}

func TestTokenVerifier_RejectsClaimsBeforeContactingGateway(t *testing.T) {
	verify := verifierFor(t, func(http.ResponseWriter, *http.Request) { t.Error("request reached the gateway") })
	cases := map[string]func(map[string]any){
		"expired":         func(c map[string]any) { c["exp"] = 10 },
		"no expiry":       func(c map[string]any) { delete(c, "exp") },
		"fractional exp":  func(c map[string]any) { c["exp"] = 20.5 },
		"no audience":     func(c map[string]any) { delete(c, "aud") },
		"string audience": func(c map[string]any) { c["aud"] = testResource },
		"other resource":  func(c map[string]any) { c["aud"] = []string{gatewayAudience, testIssuer + "/different"} },
		"no gateway aud":  func(c map[string]any) { c["aud"] = []string{testResource} },
		"other issuer":    func(c map[string]any) { c["iss"] = "https://other.example" },
		"legacy token":    func(c map[string]any) { delete(c, "token_use") },
		"subject":         func(c map[string]any) { c["sub"] = "user-1" },
	}
	for name, change := range cases {
		t.Run(name, func(t *testing.T) {
			claims := testClaims()
			change(claims)
			if _, err := verify(context.Background(), jwt(claims), nil); !errors.Is(err, auth.ErrInvalidToken) {
				t.Fatalf("got %v", err)
			}
		})
	}
	if _, err := verify(context.Background(), "a.b.c", nil); !errors.Is(err, auth.ErrInvalidToken) {
		t.Fatalf("malformed token: %v", err)
	}
}

func TestTokenVerifier_UnexpectedGatewayResponsesFailClosed(t *testing.T) {
	for _, status := range []int{http.StatusOK, http.StatusFound, http.StatusNotFound, http.StatusTooManyRequests, http.StatusServiceUnavailable} {
		verify := verifierFor(t, func(w http.ResponseWriter, _ *http.Request) {
			if status == http.StatusFound {
				w.Header().Set("Location", "/elsewhere")
			}
			w.WriteHeader(status)
		})
		_, err := verify(context.Background(), jwt(testClaims()), nil)
		if !errors.Is(err, ErrAuthUnavailable) || errors.Is(err, auth.ErrInvalidToken) {
			t.Fatalf("status %d: got %v", status, err)
		}
	}
}
