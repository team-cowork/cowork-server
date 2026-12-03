package cowork

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strings"
	"time"

	"github.com/modelcontextprotocol/go-sdk/auth"
)

const (
	gatewayAudience = "cowork-gateway"
	tokenKey        = "token"
)

var userID = regexp.MustCompile(`^\d+$`)

// ErrAuthUnavailable means the gateway could not confirm the token signature.
var ErrAuthUnavailable = errors.New("cowork authentication is temporarily unavailable")

type claims struct {
	TokenUse string      `json:"token_use"`
	Issuer   string      `json:"iss"`
	Audience []string    `json:"aud"`
	Expiry   json.Number `json:"exp"`
	Subject  string      `json:"sub"`
}

// NewTokenVerifier checks the agent access token claims for this MCP resource.
// The gateway holds the signing key, so it confirms the signature.
func NewTokenVerifier(gateway *url.URL, issuer, resource string, client *http.Client, now func() time.Time) auth.TokenVerifier {
	probe := gateway.JoinPath("/api/team/teams").String()
	return func(ctx context.Context, token string, _ *http.Request) (*auth.TokenInfo, error) {
		parts := strings.Split(token, ".")
		if len(parts) != 3 {
			return nil, auth.ErrInvalidToken
		}
		payload, err := base64.RawURLEncoding.DecodeString(parts[1])
		if err != nil {
			return nil, auth.ErrInvalidToken
		}
		var c claims
		decoder := json.NewDecoder(strings.NewReader(string(payload)))
		decoder.UseNumber()
		if decoder.Decode(&c) != nil {
			return nil, auth.ErrInvalidToken
		}
		exp, err := c.Expiry.Int64()
		if err != nil || c.TokenUse != "agent" || c.Issuer != issuer || !userID.MatchString(c.Subject) ||
			!slices.Contains(c.Audience, resource) || !slices.Contains(c.Audience, gatewayAudience) ||
			exp <= now().Unix() {
			return nil, auth.ErrInvalidToken
		}

		// The gateway verifies the signed JWT before its agent scope filter. HEAD on this protected
		// route is outside every agent scope, so only an authenticated agent JWT gets Forbidden.
		probeCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
		defer cancel()
		request, err := http.NewRequestWithContext(probeCtx, http.MethodHead, probe, nil)
		if err != nil {
			return nil, ErrAuthUnavailable
		}
		request.Header.Set("Authorization", "Bearer "+token)
		response, err := client.Do(request)
		if err != nil {
			return nil, ErrAuthUnavailable
		}
		_ = response.Body.Close()
		switch response.StatusCode {
		case http.StatusUnauthorized:
			return nil, auth.ErrInvalidToken
		case http.StatusForbidden:
			// RequireBearerToken rejects the token if it expired during this request.
			return &auth.TokenInfo{
				UserID:     c.Subject,
				Expiration: time.Unix(exp, 0),
				Extra:      map[string]any{tokenKey: token},
			}, nil
		default:
			return nil, fmt.Errorf("%w (gateway HTTP %d)", ErrAuthUnavailable, response.StatusCode)
		}
	}
}

func requestToken(info *auth.TokenInfo) string {
	if info == nil {
		return ""
	}
	token, _ := info.Extra[tokenKey].(string)
	return token
}
