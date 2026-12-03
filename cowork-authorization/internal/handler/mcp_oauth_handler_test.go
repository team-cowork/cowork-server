package handler

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/golang-jwt/jwt/v5"

	"github.com/cowork/authorization/internal/config"
	"github.com/cowork/authorization/internal/domain"
	"github.com/cowork/authorization/internal/service"
)

const (
	testIssuer      = "https://api.cowork.example"
	testResource    = testIssuer + "/"
	testConsentURL  = "cowork://oauth/consent"
	testClientID    = "https://client.example/oauth/metadata.json"
	testRedirectURI = "http://127.0.0.1:43123/callback"
	testJWTSecret   = "unit-test-secret"
	// RFC 7636 Appendix B.
	testVerifier  = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
	testChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
)

type fakeMetadataFetcher struct{ calls int }

func (f *fakeMetadataFetcher) Fetch(_ context.Context, clientID string) (*service.OAuthClientMetadata, error) {
	f.calls++
	if clientID != testClientID {
		return nil, errors.New("unknown client")
	}
	return &service.OAuthClientMetadata{
		ClientID: clientID, ClientName: "Claude Code", RedirectURIs: []string{"http://127.0.0.1/callback"},
	}, nil
}

// fakeOAuthState mirrors the Redis store: consumed requests leave a processed marker and codes are taken once.
type fakeOAuthState struct {
	requests  map[string]*service.OAuthConsentRequest
	processed map[string]bool
	codes     map[string]service.OAuthAuthorizationCode
}

func (s *fakeOAuthState) SaveConsentRequest(_ context.Context, id string, req service.OAuthConsentRequest, _ time.Duration) error {
	s.requests[id] = &req
	return nil
}

func (s *fakeOAuthState) GetConsentRequest(_ context.Context, id string) (service.OAuthConsentRequest, error) {
	if s.processed[id] {
		return service.OAuthConsentRequest{}, service.ErrConsentRequestAlreadyProcessed
	}
	req, ok := s.requests[id]
	if !ok {
		return service.OAuthConsentRequest{}, service.ErrConsentRequestNotFound
	}
	return *req, nil
}

func (s *fakeOAuthState) ConsumeConsentRequest(ctx context.Context, id string) (service.OAuthConsentRequest, error) {
	req, err := s.GetConsentRequest(ctx, id)
	if err == nil {
		s.processed[id] = true
	}
	return req, err
}

func (s *fakeOAuthState) SaveAuthorizationCode(_ context.Context, hash string, code service.OAuthAuthorizationCode, _ time.Duration) error {
	s.codes[hash] = code
	return nil
}

func (s *fakeOAuthState) TakeAuthorizationCode(_ context.Context, hash string) (service.OAuthAuthorizationCode, error) {
	code, ok := s.codes[hash]
	if !ok {
		return code, service.ErrAuthorizationCodeNotFound
	}
	delete(s.codes, hash)
	return code, nil
}

// fakeOAuthStore applies the same conditions as MCPOAuthRepository.
type fakeOAuthStore struct {
	consents []*domain.OAuthConsent
	tokens   []*domain.OAuthRefreshToken
}

func (s *fakeOAuthStore) UpsertActiveConsent(_ context.Context, consent *domain.OAuthConsent) error {
	for _, existing := range s.consents {
		if existing.UserID == consent.UserID && existing.ClientID == consent.ClientID && existing.RevokedAt == nil {
			existing.ClientName = consent.ClientName
			existing.Scopes = consent.Scopes
			existing.Resource = consent.Resource
			existing.ConsentedAt = consent.ConsentedAt
			consent.ID = existing.ID
			return nil
		}
	}
	consent.ID = int64(len(s.consents) + 1)
	s.consents = append(s.consents, consent)
	return nil
}

func (s *fakeOAuthStore) ListActiveConsentsByUser(_ context.Context, userID int64) ([]domain.OAuthConsent, error) {
	result := []domain.OAuthConsent{}
	for _, consent := range slices.Backward(s.consents) {
		if consent.UserID == userID && consent.RevokedAt == nil {
			result = append(result, *consent)
		}
	}
	return result, nil
}

func (s *fakeOAuthStore) RevokeConsentAndTokens(_ context.Context, consentID, userID int64, at time.Time) (bool, error) {
	for _, consent := range s.consents {
		if consent.ID == consentID && consent.UserID == userID && consent.RevokedAt == nil {
			consent.RevokedAt = &at
			s.revokeTokens(consentID, at)
			return true, nil
		}
	}
	return false, nil
}

func (s *fakeOAuthStore) revokeTokens(consentID int64, at time.Time) {
	for _, token := range s.tokens {
		if token.ConsentID == consentID && token.RevokedAt == nil {
			token.RevokedAt = &at
		}
	}
}

func (s *fakeOAuthStore) IssueRefreshTokenForConsent(_ context.Context, consentID int64, token *domain.OAuthRefreshToken, usedAt time.Time) error {
	consent := s.consents[consentID-1]
	if consent.RevokedAt != nil {
		return domain.ErrOAuthConsentRevoked
	}
	consent.LastUsedAt = &usedAt
	s.tokens = append(s.tokens, token)
	return nil
}

func (s *fakeOAuthStore) RotateRefreshToken(
	_ context.Context,
	oldHash, clientID, resource, requestedScope, newHash string,
	newExpiresAt, now time.Time,
) (*domain.RotatedOAuthGrant, error) {
	for _, token := range s.tokens {
		if token.TokenHash != oldHash {
			continue
		}
		consent := s.consents[token.ConsentID-1]
		scopes, err := token.RotationScopes(*consent, clientID, resource, requestedScope, now)
		if errors.Is(err, domain.ErrOAuthRefreshTokenReused) {
			s.revokeTokens(consent.ID, now)
		}
		if err != nil {
			return nil, err
		}
		token.ReplacedAt = &now
		s.tokens = append(s.tokens, &domain.OAuthRefreshToken{
			ConsentID: consent.ID, TokenHash: newHash, Scopes: domain.JoinAgentScopes(scopes),
			Resource: token.Resource, ExpiresAt: newExpiresAt,
		})
		consent.LastUsedAt = &now
		return &domain.RotatedOAuthGrant{UserID: consent.UserID, Scopes: scopes, Resource: token.Resource}, nil
	}
	return nil, domain.ErrOAuthInvalidGrant
}

type oauthTestServer struct {
	router  *gin.Engine
	fetcher *fakeMetadataFetcher
	state   *fakeOAuthState
	store   *fakeOAuthStore
}

func newOAuthTestServer() *oauthTestServer {
	gin.SetMode(gin.TestMode)
	server := &oauthTestServer{
		router:  gin.New(),
		fetcher: &fakeMetadataFetcher{},
		state: &fakeOAuthState{
			requests:  map[string]*service.OAuthConsentRequest{},
			processed: map[string]bool{},
			codes:     map[string]service.OAuthAuthorizationCode{},
		},
		store: &fakeOAuthStore{},
	}
	cfg := &config.AppConfig{
		JWTSecret: testJWTSecret, JWTAccessExpire: 30 * time.Minute, JWTRefreshExpire: 24 * time.Hour,
		PublicAPIBaseURL: testIssuer, OAuthConsentURL: testConsentURL,
	}
	svc := service.NewMCPOAuthService(cfg, server.fetcher, server.state, server.store, service.NewTokenService(cfg))
	NewMCPOAuthHandler(svc).Register(server.router)
	return server
}

func (s *oauthTestServer) do(t *testing.T, method, target string, userID string, form url.Values) *httptest.ResponseRecorder {
	t.Helper()
	var body *strings.Reader
	if form != nil {
		body = strings.NewReader(form.Encode())
	} else {
		body = strings.NewReader("")
	}
	req := httptest.NewRequest(method, target, body)
	if form != nil {
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	if userID != "" {
		req.Header.Set("X-User-Id", userID)
	}
	rec := httptest.NewRecorder()
	s.router.ServeHTTP(rec, req)
	return rec
}

func authorizeParams() url.Values {
	return url.Values{
		"response_type":         {"code"},
		"client_id":             {testClientID},
		"redirect_uri":          {testRedirectURI},
		"code_challenge":        {testChallenge},
		"code_challenge_method": {"S256"},
		"resource":              {testResource},
		"scope":                 {"chat:read workspace:read chat:read"},
		"state":                 {"xyz"},
	}
}

// authorize starts a request and returns its consent request ID.
func (s *oauthTestServer) authorize(t *testing.T) string {
	t.Helper()
	rec := s.do(t, http.MethodGet, "/oauth/authorize?"+authorizeParams().Encode(), "", nil)
	if rec.Code != http.StatusFound || rec.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("authorize status = %d headers = %v body = %s", rec.Code, rec.Header(), rec.Body)
	}
	location, err := url.Parse(rec.Header().Get("Location"))
	if err != nil || !strings.HasPrefix(location.String(), testConsentURL+"?request=") {
		t.Fatalf("authorize Location = %q", rec.Header().Get("Location"))
	}
	return location.Query().Get("request")
}

// approve approves the request and returns the authorization code.
func (s *oauthTestServer) approve(t *testing.T, requestID string) string {
	t.Helper()
	rec := s.do(t, http.MethodPost, "/oauth/consent-requests/"+requestID+"/approve", "7", nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("approve status = %d body = %s", rec.Code, rec.Body)
	}
	var body struct {
		RedirectURL string `json:"redirect_url"`
	}
	_ = json.Unmarshal(rec.Body.Bytes(), &body)
	redirect, err := url.Parse(body.RedirectURL)
	if err != nil || redirect.Host != "127.0.0.1:43123" || redirect.Path != "/callback" ||
		redirect.Query().Get("state") != "xyz" || redirect.Query().Get("code") == "" {
		t.Fatalf("approve redirect_url = %q", body.RedirectURL)
	}
	return redirect.Query().Get("code")
}

func codeForm(code string) url.Values {
	return url.Values{
		"grant_type":    {"authorization_code"},
		"code":          {code},
		"client_id":     {testClientID},
		"redirect_uri":  {testRedirectURI},
		"code_verifier": {testVerifier},
		"resource":      {testResource},
	}
}

func refreshForm(refreshToken string) url.Values {
	return url.Values{"grant_type": {"refresh_token"}, "refresh_token": {refreshToken}, "client_id": {testClientID}}
}

func decodeTokens(t *testing.T, rec *httptest.ResponseRecorder) service.OAuthTokenResponse {
	t.Helper()
	if rec.Code != http.StatusOK || rec.Header().Get("Cache-Control") != "no-store" || rec.Header().Get("Pragma") != "no-cache" {
		t.Fatalf("token status = %d headers = %v body = %s", rec.Code, rec.Header(), rec.Body)
	}
	var tokens service.OAuthTokenResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &tokens); err != nil {
		t.Fatal(err)
	}
	return tokens
}

func oauthErrorCode(t *testing.T, rec *httptest.ResponseRecorder) string {
	t.Helper()
	var body service.OAuthError
	_ = json.Unmarshal(rec.Body.Bytes(), &body)
	return body.Code
}

func TestMCPOAuthMetadata(t *testing.T) {
	t.Parallel()

	rec := newOAuthTestServer().do(t, http.MethodGet, "/.well-known/oauth-authorization-server", "", nil)
	var metadata map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &metadata); err != nil || rec.Code != http.StatusOK {
		t.Fatalf("metadata status = %d body = %s", rec.Code, rec.Body)
	}
	if metadata["issuer"] != testIssuer ||
		metadata["authorization_endpoint"] != testIssuer+"/api/authorization/oauth/authorize" ||
		metadata["token_endpoint"] != testIssuer+"/api/authorization/oauth/token" ||
		metadata["client_id_metadata_document_supported"] != true {
		t.Fatalf("metadata = %v", metadata)
	}
}

func TestMCPOAuthAuthorizeRejectsInvalidRequestsWithoutRedirect(t *testing.T) {
	t.Parallel()

	tests := []struct {
		name   string
		modify func(url.Values)
		want   string
	}{
		{"response type", func(v url.Values) { v.Set("response_type", "token") }, "unsupported_response_type"},
		{"missing pkce", func(v url.Values) { v.Del("code_challenge") }, "invalid_request"},
		{"plain pkce", func(v url.Values) { v.Set("code_challenge_method", "plain") }, "invalid_request"},
		{"unknown scope", func(v url.Values) { v.Set("scope", "chat:read admin") }, "invalid_scope"},
		{"retired MCP resource", func(v url.Values) { v.Set("resource", testIssuer+"/mcp") }, "invalid_target"},
		{"other resource", func(v url.Values) { v.Set("resource", "https://other.example/mcp") }, "invalid_target"},
		{"missing resource", func(v url.Values) { v.Del("resource") }, "invalid_target"},
		{"http client id", func(v url.Values) { v.Set("client_id", "http://client.example/c.json") }, "invalid_request"},
		{"unknown client", func(v url.Values) { v.Set("client_id", "https://unknown.example/c.json") }, "invalid_request"},
		{"other redirect", func(v url.Values) { v.Set("redirect_uri", "https://attacker.example/callback") }, "invalid_request"},
		{"loopback path", func(v url.Values) { v.Set("redirect_uri", "http://127.0.0.1:43123/other") }, "invalid_request"},
		{"localhost alias", func(v url.Values) { v.Set("redirect_uri", "http://localhost:43123/callback") }, "invalid_request"},
		{"repeated", func(v url.Values) { v.Add("redirect_uri", testRedirectURI) }, "invalid_request"},
	}
	for _, test := range tests {
		server := newOAuthTestServer()
		params := authorizeParams()
		test.modify(params)
		rec := server.do(t, http.MethodGet, "/oauth/authorize?"+params.Encode(), "", nil)
		if rec.Code != http.StatusBadRequest || rec.Header().Get("Location") != "" ||
			rec.Header().Get("Cache-Control") != "no-store" || oauthErrorCode(t, rec) != test.want {
			t.Errorf("%s: status = %d location = %q body = %s, want 400 %s", test.name, rec.Code, rec.Header().Get("Location"), rec.Body, test.want)
		}
		if len(server.state.requests) != 0 {
			t.Errorf("%s: stored a consent request", test.name)
		}
	}
}

func TestMCPOAuthAuthorizeSkipsFetchForInvalidParameters(t *testing.T) {
	t.Parallel()

	server := newOAuthTestServer()
	params := authorizeParams()
	params.Set("scope", "unknown")
	server.do(t, http.MethodGet, "/oauth/authorize?"+params.Encode(), "", nil)
	if server.fetcher.calls != 0 {
		t.Fatalf("fetcher calls = %d, want 0", server.fetcher.calls)
	}
}

func TestMCPOAuthConsentRequestLookup(t *testing.T) {
	t.Parallel()

	server := newOAuthTestServer()
	requestID := server.authorize(t)

	if rec := server.do(t, http.MethodGet, "/oauth/consent-requests/"+requestID, "", nil); rec.Code != http.StatusUnauthorized {
		t.Fatalf("lookup without user status = %d", rec.Code)
	}
	rec := server.do(t, http.MethodGet, "/oauth/consent-requests/"+requestID, "7", nil)
	var info service.OAuthConsentRequestInfo
	_ = json.Unmarshal(rec.Body.Bytes(), &info)
	if rec.Code != http.StatusOK || rec.Header().Get("Cache-Control") != "no-store" || info.RequestID != requestID ||
		info.ClientName != "Claude Code" || info.ClientID != testClientID || info.RedirectURIHost != "127.0.0.1:43123" ||
		info.Resource != testResource || !slices.Equal(info.Scopes, []string{"chat:read", "workspace:read"}) || info.ExpiresAt.IsZero() {
		t.Fatalf("lookup status = %d body = %s", rec.Code, rec.Body)
	}

	if rec := server.do(t, http.MethodGet, "/oauth/consent-requests/missing", "7", nil); rec.Code != http.StatusNotFound {
		t.Fatalf("missing lookup status = %d", rec.Code)
	}
	server.approve(t, requestID)
	if rec := server.do(t, http.MethodGet, "/oauth/consent-requests/"+requestID, "7", nil); rec.Code != http.StatusConflict {
		t.Fatalf("processed lookup status = %d", rec.Code)
	}
}

func TestMCPOAuthApproveAndDenyAreSingleUse(t *testing.T) {
	t.Parallel()

	server := newOAuthTestServer()
	requestID := server.authorize(t)
	server.approve(t, requestID)
	for _, action := range []string{"approve", "deny"} {
		rec := server.do(t, http.MethodPost, "/oauth/consent-requests/"+requestID+"/"+action, "7", nil)
		if rec.Code != http.StatusConflict {
			t.Fatalf("%s after approve status = %d", action, rec.Code)
		}
		rec = server.do(t, http.MethodPost, "/oauth/consent-requests/expired/"+action, "7", nil)
		if rec.Code != http.StatusNotFound {
			t.Fatalf("%s expired status = %d", action, rec.Code)
		}
	}
	if len(server.store.consents) != 1 || server.store.consents[0].UserID != 7 ||
		server.store.consents[0].Scopes != "chat:read workspace:read" || server.store.consents[0].ClientName != "Claude Code" {
		t.Fatalf("consents = %+v", server.store.consents)
	}

	denied := server.authorize(t)
	rec := server.do(t, http.MethodPost, "/oauth/consent-requests/"+denied+"/deny", "7", nil)
	var body struct {
		RedirectURL string `json:"redirect_url"`
	}
	_ = json.Unmarshal(rec.Body.Bytes(), &body)
	redirect, _ := url.Parse(body.RedirectURL)
	if rec.Code != http.StatusOK || rec.Header().Get("Cache-Control") != "no-store" ||
		redirect.Query().Get("error") != "access_denied" || redirect.Query().Get("state") != "xyz" || redirect.Query().Has("code") {
		t.Fatalf("deny status = %d body = %s", rec.Code, rec.Body)
	}
	if rec := server.do(t, http.MethodPost, "/oauth/consent-requests/"+denied+"/approve", "7", nil); rec.Code != http.StatusConflict {
		t.Fatalf("approve after deny status = %d", rec.Code)
	}
	if len(server.store.consents) != 1 {
		t.Fatalf("deny recorded a consent")
	}
}

func TestMCPOAuthCodeExchangeIssuesAgentToken(t *testing.T) {
	t.Parallel()

	server := newOAuthTestServer()
	code := server.approve(t, server.authorize(t))
	tokens := decodeTokens(t, server.do(t, http.MethodPost, "/oauth/token", "", codeForm(code)))
	if tokens.TokenType != "Bearer" || tokens.ExpiresIn != 600 || tokens.Scope != "chat:read workspace:read" ||
		!strings.HasPrefix(tokens.RefreshToken, service.OAuthRefreshTokenPrefix) {
		t.Fatalf("tokens = %+v", tokens)
	}
	claims := &service.Claims{}
	if _, err := jwt.ParseWithClaims(tokens.AccessToken, claims, func(*jwt.Token) (any, error) {
		return []byte(testJWTSecret), nil
	}, jwt.WithValidMethods([]string{"HS256"})); err != nil {
		t.Fatal(err)
	}
	if claims.Subject != "7" || claims.TokenUse != "agent" || claims.Scope != "chat:read workspace:read" ||
		claims.Issuer != testIssuer || !slices.Equal(claims.Audience, jwt.ClaimStrings{testResource, "cowork-gateway"}) {
		t.Fatalf("claims = %+v", claims)
	}
	if server.store.consents[0].LastUsedAt == nil || len(server.store.tokens) != 1 ||
		server.store.tokens[0].TokenHash != service.HashToken(tokens.RefreshToken) {
		t.Fatalf("store = %+v %+v", server.store.consents[0], server.store.tokens)
	}

	rec := server.do(t, http.MethodPost, "/oauth/token", "", codeForm(code))
	if rec.Code != http.StatusBadRequest || oauthErrorCode(t, rec) != "invalid_grant" {
		t.Fatalf("replayed code status = %d body = %s", rec.Code, rec.Body)
	}
}

func TestMCPOAuthCodeExchangeRejectsMismatches(t *testing.T) {
	t.Parallel()

	tests := []struct {
		name   string
		modify func(url.Values)
		want   string
	}{
		{"verifier", func(v url.Values) { v.Set("code_verifier", strings.Repeat("a", 43)) }, "invalid_grant"},
		{"redirect", func(v url.Values) { v.Set("redirect_uri", "http://127.0.0.1:43124/callback") }, "invalid_grant"},
		{"client", func(v url.Values) { v.Set("client_id", "https://other.example/c.json") }, "invalid_grant"},
		{"resource", func(v url.Values) { v.Set("resource", "https://other.example/mcp") }, "invalid_target"},
		{"missing verifier", func(v url.Values) { v.Del("code_verifier") }, "invalid_request"},
		{"grant type", func(v url.Values) { v.Set("grant_type", "password") }, "unsupported_grant_type"},
	}
	for _, test := range tests {
		server := newOAuthTestServer()
		form := codeForm(server.approve(t, server.authorize(t)))
		test.modify(form)
		rec := server.do(t, http.MethodPost, "/oauth/token", "", form)
		if rec.Code != http.StatusBadRequest || oauthErrorCode(t, rec) != test.want {
			t.Errorf("%s: status = %d body = %s, want %s", test.name, rec.Code, rec.Body, test.want)
		}
		if len(server.store.tokens) != 0 {
			t.Errorf("%s: issued a refresh token", test.name)
		}
	}
}

func TestMCPOAuthRefreshRotatesAndDetectsReuse(t *testing.T) {
	t.Parallel()

	server := newOAuthTestServer()
	code := server.approve(t, server.authorize(t))
	first := decodeTokens(t, server.do(t, http.MethodPost, "/oauth/token", "", codeForm(code)))
	firstUse := *server.store.consents[0].LastUsedAt

	narrowed := refreshForm(first.RefreshToken)
	narrowed.Set("scope", "chat:read")
	second := decodeTokens(t, server.do(t, http.MethodPost, "/oauth/token", "", narrowed))
	if second.RefreshToken == first.RefreshToken || second.Scope != "chat:read" ||
		server.store.tokens[0].ReplacedAt == nil || server.store.consents[0].LastUsedAt.Before(firstUse) {
		t.Fatalf("rotation = %+v tokens = %+v", second, server.store.tokens)
	}

	escalated := refreshForm(second.RefreshToken)
	escalated.Set("scope", "chat:read chat:write")
	if rec := server.do(t, http.MethodPost, "/oauth/token", "", escalated); oauthErrorCode(t, rec) != "invalid_scope" {
		t.Fatalf("escalation body = %s", rec.Body)
	}
	otherClient := refreshForm(second.RefreshToken)
	otherClient.Set("client_id", "https://other.example/c.json")
	if rec := server.do(t, http.MethodPost, "/oauth/token", "", otherClient); oauthErrorCode(t, rec) != "invalid_grant" {
		t.Fatalf("other client body = %s", rec.Body)
	}

	rec := server.do(t, http.MethodPost, "/oauth/token", "", refreshForm(first.RefreshToken))
	if rec.Code != http.StatusBadRequest || oauthErrorCode(t, rec) != "invalid_grant" {
		t.Fatalf("reuse status = %d body = %s", rec.Code, rec.Body)
	}
	for _, token := range server.store.tokens {
		if token.RevokedAt == nil {
			t.Fatalf("reuse left an active refresh token: %+v", token)
		}
	}
	if rec := server.do(t, http.MethodPost, "/oauth/token", "", refreshForm(second.RefreshToken)); oauthErrorCode(t, rec) != "invalid_grant" {
		t.Fatalf("refresh after reuse body = %s", rec.Body)
	}
}

func TestMCPOAuthConnectedAppsListAndDisconnect(t *testing.T) {
	t.Parallel()

	server := newOAuthTestServer()
	rec := server.do(t, http.MethodGet, "/oauth/consents", "7", nil)
	if rec.Code != http.StatusOK || strings.TrimSpace(rec.Body.String()) != "[]" {
		t.Fatalf("empty list status = %d body = %s", rec.Code, rec.Body)
	}
	tokens := decodeTokens(t, server.do(t, http.MethodPost, "/oauth/token", "", codeForm(server.approve(t, server.authorize(t)))))

	rec = server.do(t, http.MethodGet, "/oauth/consents", "7", nil)
	var consents []service.OAuthConsentInfo
	_ = json.Unmarshal(rec.Body.Bytes(), &consents)
	if len(consents) != 1 || consents[0].ClientID != testClientID || consents[0].ClientName != "Claude Code" ||
		consents[0].LastUsedAt == nil || !slices.Equal(consents[0].Scopes, []string{"chat:read", "workspace:read"}) {
		t.Fatalf("list body = %s", rec.Body)
	}
	if rec := server.do(t, http.MethodGet, "/oauth/consents", "8", nil); strings.TrimSpace(rec.Body.String()) != "[]" {
		t.Fatalf("other user list body = %s", rec.Body)
	}

	for _, test := range []struct {
		target, user string
		want         int
	}{
		{"/oauth/consents/abc", "7", http.StatusBadRequest},
		{"/oauth/consents/0", "7", http.StatusBadRequest},
		{"/oauth/consents/1", "8", http.StatusNotFound},
		{"/oauth/consents/1", "7", http.StatusNoContent},
		{"/oauth/consents/1", "7", http.StatusNotFound},
	} {
		if rec := server.do(t, http.MethodDelete, test.target, test.user, nil); rec.Code != test.want {
			t.Fatalf("DELETE %s as %s status = %d, want %d", test.target, test.user, rec.Code, test.want)
		}
	}

	rec = server.do(t, http.MethodPost, "/oauth/token", "", refreshForm(tokens.RefreshToken))
	if rec.Code != http.StatusBadRequest || oauthErrorCode(t, rec) != "invalid_grant" {
		t.Fatalf("refresh after disconnect status = %d body = %s", rec.Code, rec.Body)
	}
	if rec := server.do(t, http.MethodGet, "/oauth/consents", "7", nil); strings.TrimSpace(rec.Body.String()) != "[]" {
		t.Fatalf("list after disconnect body = %s", rec.Body)
	}
}

func TestMCPOAuthCodeExchangeAfterDisconnectFails(t *testing.T) {
	t.Parallel()

	server := newOAuthTestServer()
	code := server.approve(t, server.authorize(t))
	server.do(t, http.MethodDelete, "/oauth/consents/1", "7", nil)
	rec := server.do(t, http.MethodPost, "/oauth/token", "", codeForm(code))
	if rec.Code != http.StatusBadRequest || oauthErrorCode(t, rec) != "invalid_grant" {
		t.Fatalf("status = %d body = %s", rec.Code, rec.Body)
	}
}

func TestMCPOAuthRepeatedApprovalSharesConsentAndDisconnect(t *testing.T) {
	t.Parallel()

	server := newOAuthTestServer()
	exchange := func(requestID string) service.OAuthTokenResponse {
		code := server.approve(t, requestID)
		return decodeTokens(t, server.do(t, http.MethodPost, "/oauth/token", "", codeForm(code)))
	}
	refresh := func(token string) *httptest.ResponseRecorder {
		return server.do(t, http.MethodPost, "/oauth/token", "", refreshForm(token))
	}

	first := exchange(server.authorize(t))
	requestID := server.authorize(t)
	server.state.requests[requestID].ClientName = "Updated Client"
	server.state.requests[requestID].Scopes = []string{"chat:read"}
	second := exchange(requestID)

	rec := server.do(t, http.MethodGet, "/oauth/consents", "7", nil)
	var consents []service.OAuthConsentInfo
	if err := json.Unmarshal(rec.Body.Bytes(), &consents); err != nil || rec.Code != http.StatusOK ||
		len(consents) != 1 || consents[0].ClientName != "Updated Client" ||
		!slices.Equal(consents[0].Scopes, []string{"chat:read"}) {
		t.Fatalf("list status = %d body = %s", rec.Code, rec.Body)
	}
	first = decodeTokens(t, refresh(first.RefreshToken))
	second = decodeTokens(t, refresh(second.RefreshToken))
	if first.Scope != "chat:read" || second.Scope != "chat:read" {
		t.Fatalf("refresh scopes = %q and %q, want both chat:read", first.Scope, second.Scope)
	}

	if rec := server.do(t, http.MethodDelete, "/oauth/consents/1", "7", nil); rec.Code != http.StatusNoContent {
		t.Fatalf("disconnect status = %d body = %s", rec.Code, rec.Body)
	}
	for _, token := range server.store.tokens {
		if token.RevokedAt == nil {
			t.Fatal("disconnect left an unrevoked refresh token")
		}
	}
	for _, token := range []string{first.RefreshToken, second.RefreshToken} {
		if rec := refresh(token); rec.Code != http.StatusBadRequest || oauthErrorCode(t, rec) != "invalid_grant" {
			t.Fatalf("refresh after disconnect status = %d body = %s", rec.Code, rec.Body)
		}
	}

	third := exchange(server.authorize(t))
	if len(server.store.consents) != 2 || server.store.consents[0].RevokedAt == nil ||
		server.store.consents[1].RevokedAt != nil || server.store.tokens[len(server.store.tokens)-1].ConsentID != server.store.consents[1].ID {
		t.Fatal("reconnect did not create a new active consent")
	}
	decodeTokens(t, refresh(third.RefreshToken))
}
