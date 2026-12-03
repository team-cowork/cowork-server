package service

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/url"
	"strings"
	"time"

	"github.com/cowork/authorization/internal/config"
	"github.com/cowork/authorization/internal/domain"
)

const (
	// OAuthRefreshTokenPrefix lets secret scanners recognize a leaked MCP OAuth refresh token.
	OAuthRefreshTokenPrefix   = "cwr_"
	oauthConsentRequestTTL    = 10 * time.Minute
	oauthAuthorizationCodeTTL = 2 * time.Minute
	maxOAuthStateLength       = 1024
)

var (
	ErrConsentRequestNotFound         = errors.New("oauth consent request not found or expired")
	ErrConsentRequestAlreadyProcessed = errors.New("oauth consent request already processed")
	ErrAuthorizationCodeNotFound      = errors.New("oauth authorization code not found or expired")
	ErrOAuthConsentNotFound           = errors.New("oauth consent not found")
)

// OAuthError is an RFC 6749 error response. The authorization server returns it as JSON and
// never redirects it to an unverified redirect_uri.
type OAuthError struct {
	Code        string `json:"error"`
	Description string `json:"error_description"`
}

func (e *OAuthError) Error() string { return e.Code + ": " + e.Description }

func oauthError(code, description string) *OAuthError {
	return &OAuthError{Code: code, Description: description}
}

// OAuthClientMetadata is the validated part of a Client ID Metadata Document.
type OAuthClientMetadata struct {
	ClientID     string
	ClientName   string
	RedirectURIs []string
}

type OAuthClientMetadataFetcher interface {
	Fetch(ctx context.Context, clientID string) (*OAuthClientMetadata, error)
}

// OAuthConsentRequest is a validated authorization request waiting for the user's decision.
type OAuthConsentRequest struct {
	ClientID      string    `json:"client_id"`
	ClientName    string    `json:"client_name"`
	RedirectURI   string    `json:"redirect_uri"`
	CodeChallenge string    `json:"code_challenge"`
	Resource      string    `json:"resource"`
	Scopes        []string  `json:"scopes"`
	State         string    `json:"state"`
	ExpiresAt     time.Time `json:"expires_at"`
}

// OAuthAuthorizationCode is what a single-use authorization code grants.
type OAuthAuthorizationCode struct {
	ConsentID     int64    `json:"consent_id"`
	UserID        int64    `json:"user_id"`
	ClientID      string   `json:"client_id"`
	RedirectURI   string   `json:"redirect_uri"`
	CodeChallenge string   `json:"code_challenge"`
	Resource      string   `json:"resource"`
	Scopes        []string `json:"scopes"`
}

// MCPOAuthStateStore keeps short-lived OAuth state that every authorization replica shares.
type MCPOAuthStateStore interface {
	SaveConsentRequest(ctx context.Context, id string, req OAuthConsentRequest, ttl time.Duration) error
	// GetConsentRequest returns ErrConsentRequestNotFound or ErrConsentRequestAlreadyProcessed.
	GetConsentRequest(ctx context.Context, id string) (OAuthConsentRequest, error)
	// ConsumeConsentRequest marks the request processed atomically and returns it once.
	ConsumeConsentRequest(ctx context.Context, id string) (OAuthConsentRequest, error)
	SaveAuthorizationCode(ctx context.Context, codeHash string, code OAuthAuthorizationCode, ttl time.Duration) error
	// TakeAuthorizationCode deletes the code atomically and returns ErrAuthorizationCodeNotFound after the first call.
	TakeAuthorizationCode(ctx context.Context, codeHash string) (OAuthAuthorizationCode, error)
}

// MCPOAuthStore keeps consents and refresh tokens.
type MCPOAuthStore interface {
	UpsertActiveConsent(ctx context.Context, consent *domain.OAuthConsent) error
	ListActiveConsentsByUser(ctx context.Context, userID int64) ([]domain.OAuthConsent, error)
	RevokeConsentAndTokens(ctx context.Context, consentID, userID int64, at time.Time) (bool, error)
	// IssueRefreshTokenForConsent returns domain.ErrOAuthConsentRevoked when the consent was revoked.
	IssueRefreshTokenForConsent(ctx context.Context, consentID int64, token *domain.OAuthRefreshToken, usedAt time.Time) error
	// RotateRefreshToken applies OAuthRefreshToken.RotationScopes. On domain.ErrOAuthRefreshTokenReused it has
	// already revoked every refresh token of the consent.
	RotateRefreshToken(
		ctx context.Context,
		oldHash, clientID, resource, requestedScope, newHash string,
		newExpiresAt, now time.Time,
	) (*domain.RotatedOAuthGrant, error)
}

type OAuthServerMetadata struct {
	Issuer                            string   `json:"issuer"`
	AuthorizationEndpoint             string   `json:"authorization_endpoint"`
	TokenEndpoint                     string   `json:"token_endpoint"`
	ResponseTypesSupported            []string `json:"response_types_supported"`
	GrantTypesSupported               []string `json:"grant_types_supported"`
	CodeChallengeMethodsSupported     []string `json:"code_challenge_methods_supported"`
	TokenEndpointAuthMethodsSupported []string `json:"token_endpoint_auth_methods_supported"`
	ScopesSupported                   []string `json:"scopes_supported"`
	ClientIDMetadataDocumentSupported bool     `json:"client_id_metadata_document_supported"`
}

type OAuthConsentRequestInfo struct {
	RequestID       string    `json:"request_id"`
	ClientID        string    `json:"client_id"`
	ClientName      string    `json:"client_name"`
	Scopes          []string  `json:"scopes"`
	RedirectURIHost string    `json:"redirect_uri_host"`
	Resource        string    `json:"resource"`
	ExpiresAt       time.Time `json:"expires_at"`
}

type OAuthConsentInfo struct {
	ID          int64      `json:"id"`
	ClientID    string     `json:"client_id"`
	ClientName  string     `json:"client_name"`
	Scopes      []string   `json:"scopes"`
	ConsentedAt time.Time  `json:"consented_at"`
	LastUsedAt  *time.Time `json:"last_used_at"`
}

type OAuthTokenResponse struct {
	AccessToken  string `json:"access_token"`
	TokenType    string `json:"token_type"`
	ExpiresIn    int    `json:"expires_in"`
	RefreshToken string `json:"refresh_token"`
	Scope        string `json:"scope"`
}

// MCPOAuthService is the OAuth 2.1 authorization server for MCP clients.
type MCPOAuthService struct {
	issuer     string
	resource   string
	consentURL string
	fetcher    OAuthClientMetadataFetcher
	state      MCPOAuthStateStore
	store      MCPOAuthStore
	tokenSvc   *TokenService
	now        func() time.Time
}

func NewMCPOAuthService(
	cfg *config.AppConfig,
	fetcher OAuthClientMetadataFetcher,
	state MCPOAuthStateStore,
	store MCPOAuthStore,
	tokenSvc *TokenService,
) *MCPOAuthService {
	return &MCPOAuthService{
		issuer:     cfg.PublicAPIBaseURL,
		resource:   cfg.PublicAPIBaseURL + "/",
		consentURL: cfg.OAuthConsentURL,
		fetcher:    fetcher,
		state:      state,
		store:      store,
		tokenSvc:   tokenSvc,
		now:        time.Now,
	}
}

func (s *MCPOAuthService) Metadata() OAuthServerMetadata {
	return OAuthServerMetadata{
		Issuer:                            s.issuer,
		AuthorizationEndpoint:             s.issuer + "/api/authorization/oauth/authorize",
		TokenEndpoint:                     s.issuer + "/api/authorization/oauth/token",
		ResponseTypesSupported:            []string{"code"},
		GrantTypesSupported:               []string{"authorization_code", "refresh_token"},
		CodeChallengeMethodsSupported:     []string{"S256"},
		TokenEndpointAuthMethodsSupported: []string{"none"},
		ScopesSupported:                   domain.AgentScopes,
		ClientIDMetadataDocumentSupported: true,
	}
}

func (s *MCPOAuthService) clientMetadata(ctx context.Context, clientID string) (*OAuthClientMetadata, error) {
	if clientID == "urn:cowork:mcp:local" {
		return &OAuthClientMetadata{
			ClientID: clientID, ClientName: "cowork MCP",
			RedirectURIs: []string{"http://127.0.0.1/callback"},
		}, nil
	}
	if _, err := domain.ValidateClientIDURL(clientID); err != nil {
		return nil, oauthError("invalid_request", err.Error())
	}
	metadata, err := s.fetcher.Fetch(ctx, clientID)
	if err != nil {
		slog.Warn("Reject client metadata document", "client_id", clientID, "err", err)
		return nil, oauthError("invalid_request", "client metadata document is unavailable or invalid")
	}
	return metadata, nil
}

// Authorize validates an authorization request, stores it and returns the consent screen URL.
// Every validation failure is an *OAuthError for the caller to show instead of redirecting.
func (s *MCPOAuthService) Authorize(ctx context.Context, params url.Values) (string, error) {
	for _, name := range []string{
		"response_type", "client_id", "redirect_uri", "code_challenge", "code_challenge_method", "resource", "scope", "state",
	} {
		if len(params[name]) > 1 {
			return "", oauthError("invalid_request", name+" must not be repeated")
		}
	}
	if params.Get("response_type") != "code" {
		return "", oauthError("unsupported_response_type", "response_type must be code")
	}
	clientID := params.Get("client_id")
	redirectURI := params.Get("redirect_uri")
	if redirectURI == "" {
		return "", oauthError("invalid_request", "redirect_uri is required")
	}
	challenge := params.Get("code_challenge")
	if err := domain.ValidatePKCEChallenge(challenge, params.Get("code_challenge_method")); err != nil {
		return "", oauthError("invalid_request", "code_challenge with code_challenge_method S256 is required")
	}
	resource, err := domain.CanonicalizeResourceURI(params.Get("resource"))
	if err != nil || resource != s.resource {
		return "", oauthError("invalid_target", "resource must be the cowork gateway origin")
	}
	scopes, err := domain.NormalizeOAuthScopes(params.Get("scope"))
	if err != nil {
		return "", oauthError("invalid_scope", "scope contains an unknown value")
	}
	state := params.Get("state")
	if len(state) > maxOAuthStateLength {
		return "", oauthError("invalid_request", "state is too long")
	}

	metadata, err := s.clientMetadata(ctx, clientID)
	if err != nil {
		return "", err
	}
	if !domain.MatchesRegisteredRedirectURI(redirectURI, metadata.RedirectURIs) {
		return "", oauthError("invalid_request", "redirect_uri is not registered by the client")
	}

	requestID, _, err := s.tokenSvc.GenerateRefreshToken()
	if err != nil {
		return "", err
	}
	request := OAuthConsentRequest{
		ClientID:      clientID,
		ClientName:    metadata.ClientName,
		RedirectURI:   redirectURI,
		CodeChallenge: challenge,
		Resource:      resource,
		Scopes:        scopes,
		State:         state,
		ExpiresAt:     s.now().UTC().Add(oauthConsentRequestTTL).Truncate(time.Second),
	}
	if err := s.state.SaveConsentRequest(ctx, requestID, request, oauthConsentRequestTTL); err != nil {
		return "", fmt.Errorf("failed to store oauth consent request: %w", err)
	}
	return s.consentURL + "?" + url.Values{"request": {requestID}}.Encode(), nil
}

func (s *MCPOAuthService) ConsentRequest(ctx context.Context, id string) (*OAuthConsentRequestInfo, error) {
	request, err := s.state.GetConsentRequest(ctx, id)
	if err != nil {
		return nil, err
	}
	redirect, err := url.Parse(request.RedirectURI)
	if err != nil {
		return nil, err
	}
	return &OAuthConsentRequestInfo{
		RequestID:       id,
		ClientID:        request.ClientID,
		ClientName:      request.ClientName,
		Scopes:          request.Scopes,
		RedirectURIHost: redirect.Host,
		Resource:        request.Resource,
		ExpiresAt:       request.ExpiresAt,
	}, nil
}

// Approve records the consent and returns the client's redirect URL with a single-use authorization code.
func (s *MCPOAuthService) Approve(ctx context.Context, userID int64, id string) (string, error) {
	request, err := s.state.ConsumeConsentRequest(ctx, id)
	if err != nil {
		return "", err
	}
	consent := &domain.OAuthConsent{
		UserID:      userID,
		ClientID:    request.ClientID,
		ClientName:  request.ClientName,
		Scopes:      domain.JoinAgentScopes(request.Scopes),
		Resource:    request.Resource,
		ConsentedAt: s.now().UTC().Truncate(time.Microsecond),
	}
	if err := s.store.UpsertActiveConsent(ctx, consent); err != nil {
		return "", fmt.Errorf("failed to store oauth consent: %w", err)
	}
	code, codeHash, err := s.tokenSvc.GenerateRefreshToken()
	if err != nil {
		return "", err
	}
	if err := s.state.SaveAuthorizationCode(ctx, codeHash, OAuthAuthorizationCode{
		ConsentID:     consent.ID,
		UserID:        userID,
		ClientID:      request.ClientID,
		RedirectURI:   request.RedirectURI,
		CodeChallenge: request.CodeChallenge,
		Resource:      request.Resource,
		Scopes:        request.Scopes,
	}, oauthAuthorizationCodeTTL); err != nil {
		return "", fmt.Errorf("failed to store oauth authorization code: %w", err)
	}
	return redirectWithParams(request.RedirectURI, url.Values{"code": {code}}, request.State)
}

// Deny returns the client's redirect URL with error=access_denied.
func (s *MCPOAuthService) Deny(ctx context.Context, id string) (string, error) {
	request, err := s.state.ConsumeConsentRequest(ctx, id)
	if err != nil {
		return "", err
	}
	return redirectWithParams(request.RedirectURI, url.Values{"error": {"access_denied"}}, request.State)
}

func redirectWithParams(redirectURI string, params url.Values, state string) (string, error) {
	u, err := url.Parse(redirectURI)
	if err != nil {
		return "", err
	}
	query := u.Query()
	for key, values := range params {
		query[key] = values
	}
	if state != "" {
		query.Set("state", state)
	}
	u.RawQuery = query.Encode()
	return u.String(), nil
}

// Token handles the token endpoint. Protocol failures are *OAuthError values.
func (s *MCPOAuthService) Token(ctx context.Context, form url.Values) (*OAuthTokenResponse, error) {
	for name, values := range form {
		if len(values) > 1 {
			return nil, oauthError("invalid_request", name+" must not be repeated")
		}
	}
	if resource := form.Get("resource"); resource != "" {
		canonical, err := domain.CanonicalizeResourceURI(resource)
		if err != nil || canonical != s.resource {
			return nil, oauthError("invalid_target", "resource must be the cowork gateway origin")
		}
	}
	switch form.Get("grant_type") {
	case "authorization_code":
		return s.exchangeCode(ctx, form)
	case "refresh_token":
		return s.refresh(ctx, form)
	case "":
		return nil, oauthError("invalid_request", "grant_type is required")
	default:
		return nil, oauthError("unsupported_grant_type", "grant_type must be authorization_code or refresh_token")
	}
}

func (s *MCPOAuthService) exchangeCode(ctx context.Context, form url.Values) (*OAuthTokenResponse, error) {
	code, clientID := form.Get("code"), form.Get("client_id")
	redirectURI, verifier := form.Get("redirect_uri"), form.Get("code_verifier")
	if code == "" || clientID == "" || redirectURI == "" || verifier == "" {
		return nil, oauthError("invalid_request", "code, client_id, redirect_uri and code_verifier are required")
	}
	grant, err := s.state.TakeAuthorizationCode(ctx, HashToken(code))
	if errors.Is(err, ErrAuthorizationCodeNotFound) {
		return nil, oauthError("invalid_grant", "authorization code is invalid, expired or already used")
	}
	if err != nil {
		return nil, fmt.Errorf("failed to take oauth authorization code: %w", err)
	}
	if grant.ClientID != clientID || grant.RedirectURI != redirectURI || !domain.VerifyPKCE(verifier, grant.CodeChallenge) {
		return nil, oauthError("invalid_grant", "authorization code does not match the request")
	}
	if grant.Resource != s.resource {
		return nil, oauthError("invalid_target", "authorization code was issued for another resource")
	}

	now := s.now().UTC().Truncate(time.Microsecond)
	refreshToken, refreshHash, err := s.tokenSvc.GenerateOAuthRefreshToken()
	if err != nil {
		return nil, err
	}
	err = s.store.IssueRefreshTokenForConsent(ctx, grant.ConsentID, &domain.OAuthRefreshToken{
		ConsentID: grant.ConsentID,
		TokenHash: refreshHash,
		Scopes:    domain.JoinAgentScopes(grant.Scopes),
		Resource:  grant.Resource,
		ExpiresAt: now.Add(s.tokenSvc.RefreshExpire()),
	}, now)
	if errors.Is(err, domain.ErrOAuthConsentRevoked) {
		return nil, oauthError("invalid_grant", "consent was revoked")
	}
	if err != nil {
		return nil, fmt.Errorf("failed to store oauth refresh token: %w", err)
	}
	return s.tokenResponse(grant.UserID, grant.Scopes, grant.Resource, refreshToken, now)
}

func (s *MCPOAuthService) refresh(ctx context.Context, form url.Values) (*OAuthTokenResponse, error) {
	oldToken, clientID := form.Get("refresh_token"), form.Get("client_id")
	if oldToken == "" || clientID == "" {
		return nil, oauthError("invalid_request", "refresh_token and client_id are required")
	}
	if !strings.HasPrefix(oldToken, OAuthRefreshTokenPrefix) {
		return nil, oauthError("invalid_grant", "refresh token is invalid, expired or revoked")
	}
	now := s.now().UTC().Truncate(time.Microsecond)
	refreshToken, refreshHash, err := s.tokenSvc.GenerateOAuthRefreshToken()
	if err != nil {
		return nil, err
	}
	grant, err := s.store.RotateRefreshToken(
		ctx, HashToken(oldToken), clientID, s.resource, form.Get("scope"),
		refreshHash, now.Add(s.tokenSvc.RefreshExpire()), now,
	)
	switch {
	case errors.Is(err, domain.ErrOAuthRefreshTokenReused):
		slog.Warn("Revoke oauth consent tokens after refresh token reuse", "client_id", clientID)
		return nil, oauthError("invalid_grant", "refresh token is invalid, expired or revoked")
	case errors.Is(err, domain.ErrOAuthInvalidGrant):
		return nil, oauthError("invalid_grant", "refresh token is invalid, expired or revoked")
	case errors.Is(err, domain.ErrOAuthInvalidTarget):
		return nil, oauthError("invalid_target", "resource does not match the refresh token")
	case errors.Is(err, domain.ErrInvalidAgentScope):
		return nil, oauthError("invalid_scope", "scope exceeds the granted scope")
	case err != nil:
		return nil, fmt.Errorf("failed to rotate oauth refresh token: %w", err)
	}
	return s.tokenResponse(grant.UserID, grant.Scopes, grant.Resource, refreshToken, now)
}

func (s *MCPOAuthService) tokenResponse(
	userID int64,
	scopes []string,
	resource, refreshToken string,
	now time.Time,
) (*OAuthTokenResponse, error) {
	issuedAt := now.Truncate(time.Second)
	expiresAt := issuedAt.Add(s.tokenSvc.AgentAccessExpire())
	scope := domain.JoinAgentScopes(scopes)
	accessToken, err := s.tokenSvc.GenerateOAuthAgentAccessToken(
		userID, scope, s.issuer, []string{resource, domain.GatewayAudience}, issuedAt, expiresAt,
	)
	if err != nil {
		return nil, fmt.Errorf("failed to generate oauth access token: %w", err)
	}
	return &OAuthTokenResponse{
		AccessToken:  accessToken,
		TokenType:    "Bearer",
		ExpiresIn:    int(expiresAt.Sub(issuedAt).Seconds()),
		RefreshToken: refreshToken,
		Scope:        scope,
	}, nil
}

func (s *MCPOAuthService) ListConsents(ctx context.Context, userID int64) ([]OAuthConsentInfo, error) {
	consents, err := s.store.ListActiveConsentsByUser(ctx, userID)
	if err != nil {
		return nil, err
	}
	infos := make([]OAuthConsentInfo, len(consents))
	for index, consent := range consents {
		infos[index] = OAuthConsentInfo{
			ID:          consent.ID,
			ClientID:    consent.ClientID,
			ClientName:  consent.ClientName,
			Scopes:      strings.Fields(consent.Scopes),
			ConsentedAt: consent.ConsentedAt,
			LastUsedAt:  consent.LastUsedAt,
		}
	}
	return infos, nil
}

// RevokeConsent disconnects the client. Its refresh tokens stop working at once; issued access JWTs
// stay valid until they expire.
func (s *MCPOAuthService) RevokeConsent(ctx context.Context, userID, id int64) error {
	revoked, err := s.store.RevokeConsentAndTokens(ctx, id, userID, s.now().UTC().Truncate(time.Microsecond))
	if err != nil {
		return err
	}
	if !revoked {
		return ErrOAuthConsentNotFound
	}
	return nil
}
