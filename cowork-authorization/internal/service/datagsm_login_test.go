package service

import (
	"context"
	"crypto/rand"
	"crypto/rsa"
	"encoding/base64"
	"encoding/json"
	"errors"
	"math/big"
	"net/http"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/golang-jwt/jwt/v5"
	datagsm "github.com/tmp-it-play/datagsm-sdk-go"
	"github.com/tmp-it-play/datagsm-sdk-go/oauth"

	"github.com/cowork/authorization/internal/config"
	"github.com/cowork/authorization/internal/domain"
)

type memoryLoginAttempts struct {
	attempts map[string]LoginAttempt
	err      error
}

func (m *memoryLoginAttempts) Save(_ context.Context, key string, a LoginAttempt, _ time.Duration) error {
	if m.err != nil {
		return m.err
	}
	m.attempts[key] = a
	return nil
}
func (m *memoryLoginAttempts) Take(_ context.Context, key string) (LoginAttempt, error) {
	if m.err != nil {
		return LoginAttempt{}, m.err
	}
	a, ok := m.attempts[key]
	delete(m.attempts, key)
	if !ok {
		return a, ErrLoginAttemptNotFound
	}
	return a, nil
}

type loginFixture struct {
	login                                 *DataGSMLogin
	store                                 *memoryLoginAttempts
	key                                   *rsa.PrivateKey
	now                                   time.Time
	nonce, subject, userSubject, audience string
	userStatus                            string
	expired                               bool
	issuedAt, expiresAt, notBefore        *time.Time
	calls, jwksCalls                      int
	tokenStatus                           int
	scope                                 string
	jwksErr                               error
	tokenRequest                          map[string]string
}

func newLoginFixture(t *testing.T) *loginFixture {
	t.Helper()
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	f := &loginFixture{key: key, now: time.Date(2026, 11, 10, 0, 0, 0, 0, time.UTC), subject: "student@gsm.hs.kr", userSubject: "student@gsm.hs.kr", audience: "unit", tokenStatus: 200, scope: "openid datagsm:account_read datagsm:student_read", store: &memoryLoginAttempts{attempts: map[string]LoginAttempt{}}}
	f.login, err = NewDataGSMLogin(&config.AppConfig{DataGSMClientID: "unit", DataGSMRedirectURIs: []string{"https://app.example/callback", "cowork://oauth/callback"}}, f.store, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		f.calls++
		switch r.URL.Path {
		case "/v1/oauth/token":
			if r.Header.Get("Content-Type") != "application/json" {
				t.Error("SDK must send JSON encoding")
			}
			if err := json.NewDecoder(r.Body).Decode(&f.tokenRequest); err != nil {
				t.Fatal(err)
			}
			if f.tokenStatus != 200 {
				return jsonResponse(f.tokenStatus, `{"error":"invalid_grant","error_description":"sensitive provider text"}`), nil
			}
			expires := f.now.Add(time.Hour).Unix()
			if f.expired {
				expires = f.now.Add(-31 * time.Second).Unix()
			}
			claims := jwt.MapClaims{"iss": oauth.DefaultAuthorizationURL, "sub": f.subject, "aud": []string{f.audience}, "nonce": f.nonce, "iat": f.now.Add(-time.Minute).Unix(), "exp": expires}
			for name, value := range map[string]*time.Time{"iat": f.issuedAt, "exp": f.expiresAt, "nbf": f.notBefore} {
				if value != nil {
					claims[name] = value.Unix()
				}
			}
			token := jwt.NewWithClaims(jwt.SigningMethodRS256, claims)
			token.Header["kid"] = "unit-key"
			signed, err := token.SignedString(f.key)
			if err != nil {
				t.Fatal(err)
			}
			body, _ := json.Marshal(oauth.Token{AccessToken: "provider-token", TokenType: "Bearer", ExpiresIn: 3600, Scope: f.scope, IDToken: &signed})
			return jsonResponse(200, string(body)), nil
		case "/v1/oauth/jwks":
			f.jwksCalls++
			if f.jwksErr != nil {
				return nil, f.jwksErr
			}
			keys := oauth.JWKS{Keys: []oauth.JWK{{KeyID: "unit-key", KeyType: "RSA", N: base64.RawURLEncoding.EncodeToString(f.key.N.Bytes()), E: base64.RawURLEncoding.EncodeToString(big.NewInt(int64(f.key.E)).Bytes())}}}
			body, _ := json.Marshal(keys)
			return jsonResponse(200, string(body)), nil
		case "/userinfo":
			if r.Header.Get("Authorization") != "Bearer provider-token" {
				t.Error("missing bearer token")
			}
			info := eligibleUser()
			info.Subject = f.userSubject
			if f.userStatus != "" {
				info.Status = f.userStatus
			}
			body, _ := json.Marshal(info)
			return jsonResponse(200, string(body)), nil
		default:
			t.Fatalf("unexpected provider path %s", r.URL.Path)
			return nil, nil
		}
	})})
	if err != nil {
		t.Fatal(err)
	}
	f.login.now = func() time.Time { return f.now }
	t.Cleanup(f.login.Close)
	return f
}
func (f *loginFixture) begin(t *testing.T) (string, url.Values) {
	t.Helper()
	raw, session, err := f.login.Begin(context.Background(), "https://app.example/callback", 0)
	if err != nil {
		t.Fatal(err)
	}
	u, err := url.Parse(raw)
	if err != nil {
		t.Fatal(err)
	}
	q := u.Query()
	f.nonce = q.Get("nonce")
	if q.Get("code_challenge_method") != "S256" || f.nonce == "" || q.Get("state") == "" || strings.Contains(raw, "code_verifier") {
		t.Fatal("invalid authorization URL")
	}
	if q.Get("scope") != "openid datagsm:account_read datagsm:student_read" {
		t.Fatal("missing explicit scopes")
	}
	return session, url.Values{"state": {q.Get("state")}, "code": {"provider-code"}}
}

// complete follows the CompleteLogin path: it consumes the attempt, then completes it.
func (f *loginFixture) complete(session string, callback url.Values) (*oauth.UserInfo, error) {
	attempt, err := f.login.take(context.Background(), session)
	if err != nil {
		return nil, err
	}
	return f.login.CompleteAttempt(context.Background(), attempt, callback)
}

func eligibleUser() *oauth.UserInfo {
	return &oauth.UserInfo{ID: 99, Subject: "student@gsm.hs.kr", Email: "student@gsm.hs.kr", Role: "USER", Status: "ACTIVE", ObjectType: datagsm.Ptr("STUDENT"), Student: &datagsm.Student{ID: 501, Name: "Student", Sex: datagsm.SexMan, Role: datagsm.StudentRole("GRADUATE")}}
}

func TestServerManagedLogin(t *testing.T) {
	f := newLoginFixture(t)
	session, callback := f.begin(t)
	attempt := f.store.attempts[HashToken(session)]
	user, err := f.complete(session, callback)
	if err != nil || user.ID != 99 {
		t.Fatalf("user=%+v err=%v", user, err)
	}
	if f.tokenRequest["code_verifier"] != attempt.Authorization.CodeVerifier || f.tokenRequest["redirect_uri"] != attempt.RedirectURI {
		t.Fatal("exchange did not use saved attempt")
	}
	before := f.calls
	if _, err = f.complete(session, callback); !errors.Is(err, ErrAuthenticationRejected) || f.calls != before {
		t.Fatal("replayed attempt reached the provider")
	}
	// The same signing key is reused across independent, single-use login attempts.
	session, callback = f.begin(t)
	if _, err = f.complete(session, callback); err != nil {
		t.Fatal(err)
	}
	if f.jwksCalls != 1 {
		t.Fatalf("JWKS calls=%d", f.jwksCalls)
	}
}
func TestLoginAttemptBoundaries(t *testing.T) {
	for _, name := range []string{"different client", "state mismatch", "expired attempt", "provider denial", "duplicate code", "missing provider"} {
		t.Run(name, func(t *testing.T) {
			f := newLoginFixture(t)
			session, callback := f.begin(t)
			switch name {
			case "different client":
				session = oauth.NewCodeVerifier()
			case "state mismatch":
				callback.Set("state", "wrong")
			case "expired attempt":
				f.now = f.now.Add(LoginAttemptTTL)
			case "provider denial":
				callback.Del("code")
				callback.Set("error", "access_denied")
			case "duplicate code":
				callback.Add("code", "another")
			case "missing provider":
				key := HashToken(session)
				attempt := f.store.attempts[key]
				attempt.Provider = ""
				f.store.attempts[key] = attempt
			}
			if _, err := f.complete(session, callback); !errors.Is(err, ErrAuthenticationRejected) || f.calls != 0 {
				t.Fatalf("err=%v provider calls=%d", err, f.calls)
			}
		})
	}
}
func TestOIDCIdentityVerification(t *testing.T) {
	for _, name := range []string{"wrong nonce", "wrong audience", "expired ID token", "different UserInfo subject", "inactive account"} {
		t.Run(name, func(t *testing.T) {
			f := newLoginFixture(t)
			session, callback := f.begin(t)
			switch name {
			case "wrong nonce":
				f.nonce = "wrong"
			case "wrong audience":
				f.audience = "another-client"
			case "expired ID token":
				f.expired = true
			case "different UserInfo subject":
				f.userSubject = "other@gsm.hs.kr"
			case "inactive account":
				f.userStatus = "INACTIVE"
			}
			if _, err := f.complete(session, callback); !errors.Is(err, ErrAuthenticationRejected) {
				t.Fatalf("accepted invalid OIDC identity: %v", err)
			}
		})
	}
}

func TestLoginScopeConsent(t *testing.T) {
	for _, tc := range []struct {
		scope string
		want  error
	}{
		{"", nil},
		{"openid datagsm:account_read datagsm:student_read", nil},
		{"openid datagsm:account_read", ErrAuthenticationRejected},
		{"datagsm:account_read datagsm:student_read", ErrAuthenticationRejected},
	} {
		t.Run(tc.scope, func(t *testing.T) {
			f := newLoginFixture(t)
			f.scope = tc.scope
			session, callback := f.begin(t)
			user, err := f.complete(session, callback)
			if !errors.Is(err, tc.want) || (tc.want == nil && user == nil) {
				t.Fatalf("user=%v err=%v", user, err)
			}
		})
	}
}

func TestLoginIDTokenClockSkew(t *testing.T) {
	for _, tc := range []struct {
		name          string
		iat, nbf, exp time.Duration
		valid         bool
	}{
		{"current", -time.Minute, 0, time.Hour, true},
		{"issued 30 seconds ahead", 30 * time.Second, 0, time.Hour, true},
		{"issued beyond allowance", 31 * time.Second, 0, time.Hour, false},
		{"not-before 30 seconds ahead", -time.Minute, 30 * time.Second, time.Hour, true},
		{"not-before beyond allowance", -time.Minute, 31 * time.Second, time.Hour, false},
		{"expired within allowance", -time.Minute, -time.Minute, -29 * time.Second, true},
		{"expired beyond allowance", -time.Minute, -time.Minute, -30 * time.Second, false},
		{"near expiry is still valid", -time.Minute, -time.Minute, 10 * time.Second, true},
		{"short-lived future issuance", 5 * time.Second, 5 * time.Second, 10 * time.Second, true},
		{"inverted lifetime", 10 * time.Second, 0, 5 * time.Second, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			f := newLoginFixture(t)
			f.issuedAt, f.notBefore, f.expiresAt = datagsm.Ptr(f.now.Add(tc.iat)), datagsm.Ptr(f.now.Add(tc.nbf)), datagsm.Ptr(f.now.Add(tc.exp))
			session, callback := f.begin(t)
			_, err := f.complete(session, callback)
			if (tc.valid && err != nil) || (!tc.valid && !errors.Is(err, ErrAuthenticationRejected)) {
				t.Fatalf("valid=%v err=%v", tc.valid, err)
			}
			if tc.valid {
				session, callback = f.begin(t)
				f.nonce = "wrong"
				if _, err = f.complete(session, callback); !errors.Is(err, ErrAuthenticationRejected) {
					t.Fatalf("clock skew bypassed nonce validation: %v", err)
				}
			}
		})
	}
}

func TestLoginVerifiesCachedSigningKeysDuringProviderOutage(t *testing.T) {
	f := newLoginFixture(t)
	session, callback := f.begin(t)
	if _, err := f.complete(session, callback); err != nil {
		t.Fatal(err)
	}
	f.now = f.now.Add(16 * time.Minute)
	f.jwksErr = errors.New("provider unavailable")
	for _, invalidNonce := range []bool{false, false, true} {
		session, callback = f.begin(t)
		if invalidNonce {
			f.nonce = "invalid"
		}
		_, err := f.complete(session, callback)
		if (!invalidNonce && err != nil) || (invalidNonce && !errors.Is(err, ErrAuthenticationRejected)) {
			t.Fatalf("invalidNonce=%v err=%v", invalidNonce, err)
		}
	}
	if f.jwksCalls != 2 {
		t.Fatalf("outage bypassed refresh cooldown: %d calls", f.jwksCalls)
	}
}

func TestLoginStorageAndOriginPolicy(t *testing.T) {
	f := newLoginFixture(t)
	for _, origin := range []string{"", "https://app.example"} {
		if !f.login.AllowsOrigin(origin) {
			t.Fatal(origin)
		}
	}
	for _, origin := range []string{"null", "https://app.example.evil.test", "https://evil.example", "cowork://oauth"} {
		if f.login.AllowsOrigin(origin) {
			t.Fatal(origin)
		}
	}
	if _, _, err := f.login.Begin(context.Background(), "https://evil.example/callback", 0); !errors.Is(err, ErrInvalidLoginRequest) {
		t.Fatal(err)
	}
	f.store.err = errors.New("Redis unavailable")
	if _, _, err := f.login.Begin(context.Background(), "https://app.example/callback", 0); !errors.Is(err, ErrAuthenticationUnavailable) {
		t.Fatal(err)
	}
}
func TestProviderErrorClassification(t *testing.T) {
	for _, tc := range []struct{ err, want error }{
		{&datagsm.APIError{StatusCode: 400, Code: "invalid_grant", Message: "private"}, ErrAuthenticationRejected},
		{&datagsm.APIError{StatusCode: 401, Code: "invalid_client", Message: "private"}, ErrAuthenticationUnavailable},
		{&datagsm.APIError{StatusCode: 403, Message: "private"}, ErrAuthenticationUnavailable},
		{&datagsm.APIError{StatusCode: 500, Message: "private"}, ErrAuthenticationUnavailable},
		{errors.New("network private"), ErrAuthenticationUnavailable},
	} {
		if got := providerError(tc.err); !errors.Is(got, tc.want) || strings.Contains(got.Error(), "private") {
			t.Fatal(got)
		}
	}
	var limited *ProviderRateLimitError
	if !errors.As(providerError(&datagsm.APIError{StatusCode: 429, RetryAfter: "60"}), &limited) || limited.RetryAfter != "60" {
		t.Fatal("lost rate limit")
	}
}
func TestStudentLoginAllowsNullableProfile(t *testing.T) {
	cfg := &config.AppConfig{JWTSecret: "unit-secret", JWTAccessExpire: time.Minute, JWTRefreshExpire: time.Hour}
	for _, tc := range []struct {
		name   string
		mutate func(*oauth.UserInfo)
		valid  bool
	}{
		{"nullable major and school numbers", func(*oauth.UserInfo) {}, true},
		{"provider admin receives member session", func(u *oauth.UserInfo) { u.Role = "ADMIN" }, true},
		{"unknown student role is retained", func(u *oauth.UserInfo) { u.Student.Role = "NEW_ROLE" }, true},
		{"teacher", func(u *oauth.UserInfo) { u.ObjectType = datagsm.Ptr("TEACHER") }, false},
		{"missing student scope", func(u *oauth.UserInfo) { u.Student = nil }, false},
		{"unknown platform role", func(u *oauth.UserInfo) { u.Role = "SUPER_ADMIN" }, false},
		{"invalid school number", func(u *oauth.UserInfo) { u.Student.Grade = datagsm.Ptr(256) }, false},
		{"invalid identity", func(u *oauth.UserInfo) { u.ID = 0 }, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			info := eligibleUser()
			tc.mutate(info)
			identity := &fakeIdentityCoordinator{userID: 27}
			store := &fakeRefreshTokenStore{}
			svc := NewAuthService(cfg, identity, store, NewTokenService(cfg), nil, nil)
			var pair *TokenPair
			command, err := svc.dataGSMCommand(domain.UserIdentityCommandUpsert, info, nil, nil)
			if err == nil {
				pair, err = svc.commitIdentityAndIssueSession(context.Background(), command)
			}
			if tc.valid {
				if err != nil || pair == nil || identity.command.Student.Major != nil || identity.command.Student.Grade != nil || identity.command.SchemaVersion != domain.UserIdentityCommandSchemaVersion {
					t.Fatalf("pair=%+v err=%v command=%+v", pair, err, identity.command)
				}
				if identity.command.ProviderSubject != "99" || identity.command.Student.DataGSMStudentID == nil || *identity.command.Student.DataGSMStudentID != 501 {
					t.Fatalf("expected provider account 99 and student 501: %+v", identity.command)
				}
				if store.createdToken.UserID != 27 || store.createdToken.Email != "committed@example.com" || store.createdToken.GsmRole != "GENERAL_STUDENT" {
					t.Fatal("session did not use the committed account claims")
				}
			} else if err == nil || identity.calls != 0 || store.createdToken != nil {
				t.Fatal("ineligible user received a session")
			}
		})
	}
}

func TestDataGSMLinkIsBoundToTheUserWhoStartedItAndCarriesTheStudent(t *testing.T) {
	f := newLoginFixture(t)
	cfg := &config.AppConfig{JWTSecret: "unit-secret", JWTAccessExpire: time.Minute, JWTRefreshExpire: time.Hour}
	identity := &fakeIdentityCoordinator{userID: 7}
	svc := NewAuthService(cfg, identity, &fakeRefreshTokenStore{}, NewTokenService(cfg), f.login, nil)
	beginLink := func(userID int64) (string, url.Values) {
		raw, session, err := svc.BeginLink(context.Background(), userID, ProviderDataGSM, "https://app.example/callback")
		if err != nil {
			t.Fatal(err)
		}
		u, _ := url.Parse(raw)
		f.nonce = u.Query().Get("nonce")
		return session, url.Values{"state": {u.Query().Get("state")}, "code": {"provider-code"}}
	}

	session, callback := beginLink(7)
	if err := svc.CompleteLink(context.Background(), 8, session, callback); !errors.Is(err, ErrAuthenticationRejected) || f.calls != 0 {
		t.Fatalf("another user completed the link: err=%v calls=%d", err, f.calls)
	}
	session, callback = beginLink(7)
	if _, err := svc.CompleteLogin(context.Background(), session, callback, ""); !errors.Is(err, ErrAuthenticationRejected) || f.calls != 0 {
		t.Fatalf("a link attempt signed in: err=%v calls=%d", err, f.calls)
	}

	session, callback = beginLink(7)
	if err := svc.CompleteLink(context.Background(), 7, session, callback); err != nil {
		t.Fatal(err)
	}
	command := identity.command
	if command.CommandType != domain.UserIdentityCommandLink || command.AccountID == nil || *command.AccountID != 7 ||
		command.Provider != ProviderDataGSM || command.ProviderSubject != "99" ||
		command.Student == nil || command.Student.DataGSMStudentID == nil || *command.Student.DataGSMStudentID != 501 {
		t.Fatalf("unexpected link command %+v", command)
	}

	identity.err = ErrIdentityAlreadyLinked
	session, callback = beginLink(7)
	if err := svc.CompleteLink(context.Background(), 7, session, callback); !errors.Is(err, ErrIdentityAlreadyLinked) {
		t.Fatalf("err=%v", err)
	}
}

func TestStandaloneDataGSMOnlySignsInLinkedAccounts(t *testing.T) {
	f := newLoginFixture(t)
	cfg := &config.AppConfig{JWTSecret: "unit-secret", JWTAccessExpire: time.Minute, JWTRefreshExpire: time.Hour}
	identity := &fakeIdentityCoordinator{userID: 7}
	svc := NewAuthService(cfg, identity, &fakeRefreshTokenStore{}, NewTokenService(cfg), f.login, nil)
	if _, _, err := svc.BeginLogin(context.Background(), "", "https://app.example/callback"); !errors.Is(err, ErrInvalidLoginRequest) {
		t.Fatalf("an empty provider started DataGSM without GitHub: err=%v", err)
	}
	raw, _, err := svc.BeginLogin(context.Background(), ProviderDataGSM, "https://app.example/callback")
	if err != nil || !strings.Contains(raw, "nonce=") {
		t.Fatalf("DataGSM login did not start: url=%q err=%v", raw, err)
	}
	// Attempts saved before the provider field existed are DataGSM attempts.
	for _, provider := range []string{"", ProviderDataGSM} {
		session, callback := f.begin(t)
		attempt := f.store.attempts[HashToken(session)]
		attempt.Provider = provider
		f.store.attempts[HashToken(session)] = attempt
		result, err := svc.CompleteLogin(context.Background(), session, callback, "")
		if err != nil || result.Tokens == nil || identity.command.CommandType != domain.UserIdentityCommandSignIn ||
			identity.command.Provider != ProviderDataGSM || identity.command.GitHubIdentity != nil {
			t.Fatalf("provider %q: result=%+v err=%v command=%+v", provider, result, err, identity.command)
		}
	}
	// The user service refuses SIGN_IN without a DataGSM binding, so no account is created.
	identity.err = ErrGitHubLoginRequired
	session, callback := f.begin(t)
	if result, err := svc.CompleteLogin(context.Background(), session, callback, ""); !errors.Is(err, ErrGitHubLoginRequired) || result != nil {
		t.Fatalf("unlinked DataGSM signed in: result=%+v err=%v", result, err)
	}
}
