package domain

import (
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"net"
	"net/netip"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"time"
)

// GatewayAudience is the aud value Gateway requires on agent JWTs that carry an aud claim.
// MCP OAuth access JWTs include both MCP_RESOURCE_URL and GatewayAudience so cowork's MCP server
// can forward the token to Gateway without sharing the JWT signing key. This is an intentional
// exception to the MCP spec's no-token-passthrough rule, bounded to cowork-owned MCP/Gateway and
// enforced by Gateway's aud check and AgentScopeWebFilter. Switch to RFC 8693 token exchange with
// an MCP-only aud if third-party MCP servers or non-Gateway APIs are added.
// Added 2026-12-01 by Sean-mn.
const GatewayAudience = "cowork-gateway"

var (
	ErrOAuthInvalidGrant       = errors.New("invalid oauth grant")
	ErrOAuthInvalidTarget      = errors.New("invalid oauth resource")
	ErrOAuthRefreshTokenReused = errors.New("oauth refresh token reused")
	ErrOAuthConsentRevoked     = errors.New("oauth consent revoked")
)

// OAuthConsent records that a user allowed an MCP client to act with the given scopes.
type OAuthConsent struct {
	ID          int64      `gorm:"primaryKey;autoIncrement;column:id"`
	UserID      int64      `gorm:"column:user_id;not null"`
	ClientID    string     `gorm:"size:512;column:client_id;not null"`
	ClientName  string     `gorm:"size:200;column:client_name;not null"`
	Scopes      string     `gorm:"size:255;column:scopes;not null"`
	Resource    string     `gorm:"size:512;column:resource;not null"`
	ConsentedAt time.Time  `gorm:"column:consented_at;not null"`
	LastUsedAt  *time.Time `gorm:"column:last_used_at"`
	RevokedAt   *time.Time `gorm:"column:revoked_at"`
	CreatedAt   time.Time  `gorm:"column:created_at;autoCreateTime:nano"`
}

func (OAuthConsent) TableName() string {
	return "tb_oauth_consents"
}

// OAuthRefreshToken is one generation of a rotating MCP OAuth refresh token. Only its hash is stored.
type OAuthRefreshToken struct {
	ID         int64      `gorm:"primaryKey;autoIncrement;column:id"`
	ConsentID  int64      `gorm:"column:consent_id;not null"`
	TokenHash  string     `gorm:"type:char(64) CHARACTER SET ascii COLLATE ascii_bin;column:token_hash;not null"`
	Scopes     string     `gorm:"size:255;column:scopes;not null"`
	Resource   string     `gorm:"size:512;column:resource;not null"`
	ExpiresAt  time.Time  `gorm:"column:expires_at;not null"`
	ReplacedAt *time.Time `gorm:"column:replaced_at"`
	RevokedAt  *time.Time `gorm:"column:revoked_at"`
	CreatedAt  time.Time  `gorm:"column:created_at;autoCreateTime:nano"`
}

func (OAuthRefreshToken) TableName() string {
	return "tb_oauth_refresh_tokens"
}

// RotatedOAuthGrant is what a refresh token rotation grants to the new access JWT.
type RotatedOAuthGrant struct {
	UserID   int64
	Scopes   []string
	Resource string
}

// RotationScopes checks that the token can be rotated for the client and returns the scopes of the new token.
// It returns ErrOAuthRefreshTokenReused for a token that was already rotated; the caller must then revoke
// every refresh token of the consent.
func (t OAuthRefreshToken) RotationScopes(
	consent OAuthConsent,
	clientID, resource, requestedScope string,
	now time.Time,
) ([]string, error) {
	if consent.ClientID != clientID {
		return nil, ErrOAuthInvalidGrant
	}
	if t.ReplacedAt != nil {
		return nil, ErrOAuthRefreshTokenReused
	}
	if t.RevokedAt != nil || consent.RevokedAt != nil || !t.ExpiresAt.After(now) {
		return nil, ErrOAuthInvalidGrant
	}
	if resource != "" {
		canonical, err := CanonicalizeResourceURI(resource)
		if err != nil || canonical != t.Resource {
			return nil, ErrOAuthInvalidTarget
		}
	}
	consentScopes := strings.Fields(consent.Scopes)
	granted := slices.DeleteFunc(strings.Fields(t.Scopes), func(s string) bool {
		return !slices.Contains(consentScopes, s)
	})
	if len(granted) == 0 {
		return nil, ErrOAuthInvalidGrant
	}
	return NormalizeRefreshScopes(requestedScope, granted)
}

// NormalizeOAuthScopes grants every agent scope when the request omits scope.
// It rejects unknown scopes and returns the rest sorted without duplicates.
func NormalizeOAuthScopes(raw string) ([]string, error) {
	if strings.TrimSpace(raw) == "" {
		return slices.Sorted(slices.Values(AgentScopes)), nil
	}
	return NormalizeAgentScopes(strings.Fields(raw))
}

// NormalizeRefreshScopes keeps the granted scopes when the request omits scope and rejects any escalation.
func NormalizeRefreshScopes(raw string, granted []string) ([]string, error) {
	if strings.TrimSpace(raw) == "" {
		return slices.Sorted(slices.Values(granted)), nil
	}
	scopes, err := NormalizeAgentScopes(strings.Fields(raw))
	if err != nil {
		return nil, err
	}
	for _, scope := range scopes {
		if !slices.Contains(granted, scope) {
			return nil, ErrInvalidAgentScope
		}
	}
	return scopes, nil
}

// ValidatePKCEChallenge accepts only S256 challenges of 43 to 128 base64url characters (RFC 7636).
func ValidatePKCEChallenge(challenge, method string) error {
	if method != "S256" || len(challenge) < 43 || len(challenge) > 128 {
		return errors.New("invalid PKCE challenge")
	}
	for _, r := range challenge {
		if !isBase64URLRune(r) {
			return errors.New("invalid PKCE challenge")
		}
	}
	return nil
}

// VerifyPKCE checks an RFC 7636 code verifier against an S256 challenge in constant time.
func VerifyPKCE(verifier, challenge string) bool {
	if len(verifier) < 43 || len(verifier) > 128 {
		return false
	}
	for _, r := range verifier {
		if !isBase64URLRune(r) && r != '.' && r != '~' {
			return false
		}
	}
	sum := sha256.Sum256([]byte(verifier))
	computed := base64.RawURLEncoding.EncodeToString(sum[:])
	return subtle.ConstantTimeCompare([]byte(computed), []byte(challenge)) == 1
}

func isBase64URLRune(r rune) bool {
	return r >= 'A' && r <= 'Z' || r >= 'a' && r <= 'z' || r >= '0' && r <= '9' || r == '-' || r == '_'
}

// MatchesRegisteredRedirectURI allows an exact match. For loopback HTTP redirects it also allows a
// different port when the host, path and query are identical (RFC 8252 section 7.3).
func MatchesRegisteredRedirectURI(requested string, registered []string) bool {
	req, ok := parseRedirectURI(requested)
	if !ok {
		return false
	}
	for _, candidate := range registered {
		reg, ok := parseRedirectURI(candidate)
		if !ok {
			continue
		}
		if candidate == requested {
			return true
		}
		if req.Scheme == "http" && reg.Scheme == "http" && isLoopbackHost(req.Hostname()) &&
			req.Hostname() == reg.Hostname() && req.Path == reg.Path && req.RawQuery == reg.RawQuery &&
			req.RawPath == reg.RawPath {
			return true
		}
	}
	return false
}

// ValidateRedirectURI reports whether raw is an acceptable OAuth redirect URI:
// HTTPS, loopback HTTP, or a non-web custom scheme, without userinfo or fragment.
func ValidateRedirectURI(raw string) bool {
	_, ok := parseRedirectURI(raw)
	return ok
}

func parseRedirectURI(raw string) (*url.URL, bool) {
	if raw == "" || strings.Contains(raw, "#") {
		return nil, false
	}
	u, err := url.Parse(raw)
	if err != nil || u.Scheme == "" || u.User != nil {
		return nil, false
	}
	scheme := strings.ToLower(u.Scheme)
	switch scheme {
	case "https":
		if u.Host == "" || !validPort(u.Port()) {
			return nil, false
		}
	case "http":
		if u.Host == "" || !isLoopbackHost(strings.ToLower(u.Hostname())) || !validPort(u.Port()) {
			return nil, false
		}
	case "javascript", "data", "vbscript", "file", "blob", "about":
		return nil, false
	}
	return u, true
}

func validPort(port string) bool {
	if port == "" {
		return true
	}
	n, err := strconv.Atoi(port)
	return err == nil && n >= 1 && n <= 65535
}

func isLoopbackHost(host string) bool {
	return host == "localhost" || host == "127.0.0.1" || host == "::1"
}

// IsLoopbackHTTPURL reports whether u is an http URL on a loopback host.
func IsLoopbackHTTPURL(u *url.URL) bool {
	if u.Scheme != "http" {
		return false
	}
	host := u.Hostname()
	return host == "localhost" || net.ParseIP(host).IsLoopback()
}

// CanonicalizeResourceURI validates an RFC 8707 resource and returns its canonical form.
// It lowercases the scheme and host, drops the default port and the trailing slash, and uses "/" for an empty path.
func CanonicalizeResourceURI(raw string) (string, error) {
	invalid := errors.New("resource must be an absolute HTTPS or loopback HTTP URI")
	u, err := url.Parse(raw)
	if err != nil || u.Host == "" || u.User != nil || u.Fragment != "" || strings.Contains(raw, "#") ||
		u.RawQuery != "" || u.ForceQuery || u.Opaque != "" || !validPort(u.Port()) {
		return "", invalid
	}
	u.Scheme = strings.ToLower(u.Scheme)
	if u.Scheme != "https" && !IsLoopbackHTTPURL(u) {
		return "", invalid
	}
	host := strings.ToLower(u.Hostname())
	port := u.Port()
	if u.Scheme == "https" && port == "443" || u.Scheme == "http" && port == "80" {
		port = ""
	}
	if strings.Contains(host, ":") {
		host = "[" + host + "]"
	}
	if port != "" {
		host += ":" + port
	}
	u.Host = host
	u.Path = strings.TrimRight(u.Path, "/")
	u.RawPath = strings.TrimRight(u.RawPath, "/")
	if u.Path == "" {
		u.Path, u.RawPath = "/", ""
	}
	return u.String(), nil
}

// maxClientIDLength matches tb_oauth_consents.client_id.
const maxClientIDLength = 512

// ValidateClientIDURL validates a Client ID Metadata Document URL before the server fetches it.
// The host must be a public name or a globally routable IP address.
func ValidateClientIDURL(raw string) (*url.URL, error) {
	invalid := errors.New("client_id must be an HTTPS URL with a path on a public host")
	u, err := url.Parse(raw)
	if err != nil || len(raw) > maxClientIDLength || u.Scheme != "https" || u.Host == "" || u.User != nil || u.Fragment != "" ||
		strings.Contains(raw, "#") || u.Path == "" || u.Path == "/" || !validPort(u.Port()) {
		return nil, invalid
	}
	for _, segment := range strings.Split(u.Path, "/") {
		if segment == "." || segment == ".." {
			return nil, invalid
		}
	}
	host := strings.ToLower(strings.TrimSuffix(u.Hostname(), "."))
	if host == "" || host == "localhost" || strings.HasSuffix(host, ".localhost") ||
		strings.HasSuffix(host, ".local") || strings.HasSuffix(host, ".internal") {
		return nil, invalid
	}
	if addr, err := netip.ParseAddr(host); err == nil && !IsPublicIP(addr) {
		return nil, invalid
	}
	return u, nil
}

var nonPublicPrefixes = []netip.Prefix{
	netip.MustParsePrefix("0.0.0.0/8"),
	netip.MustParsePrefix("100.64.0.0/10"),
	netip.MustParsePrefix("192.0.0.0/24"),
	netip.MustParsePrefix("192.0.2.0/24"),
	netip.MustParsePrefix("198.18.0.0/15"),
	netip.MustParsePrefix("198.51.100.0/24"),
	netip.MustParsePrefix("203.0.113.0/24"),
	netip.MustParsePrefix("240.0.0.0/4"),
	netip.MustParsePrefix("64:ff9b::/96"),
	netip.MustParsePrefix("100::/64"),
	netip.MustParsePrefix("2001:db8::/32"),
}

// IsPublicIP reports whether the address is globally routable. IPv4-mapped IPv6 addresses are checked as IPv4.
func IsPublicIP(addr netip.Addr) bool {
	addr = addr.Unmap()
	if !addr.IsValid() || !addr.IsGlobalUnicast() || addr.IsPrivate() || addr.IsLoopback() ||
		addr.IsLinkLocalUnicast() || addr.IsLinkLocalMulticast() || addr.IsMulticast() || addr.IsUnspecified() ||
		addr == netip.AddrFrom4([4]byte{255, 255, 255, 255}) {
		return false
	}
	for _, prefix := range nonPublicPrefixes {
		if prefix.Contains(addr) {
			return false
		}
	}
	return true
}
