package cowork

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"
)

type fakeGateway struct {
	mu       sync.Mutex
	requests []*http.Request
	bodies   []string
	respond  func(n int, r *http.Request, w http.ResponseWriter)
}

func (g *fakeGateway) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	body, _ := io.ReadAll(r.Body)
	g.mu.Lock()
	g.requests = append(g.requests, r)
	g.bodies = append(g.bodies, string(body))
	n := len(g.requests)
	g.mu.Unlock()
	g.respond(n, r, w)
}

func newTestTools(t *testing.T, gateway http.Handler) (*Tools, *[]time.Duration) {
	t.Helper()
	server := httptest.NewServer(gateway)
	t.Cleanup(server.Close)
	base, _ := url.Parse(server.URL)
	waits := &[]time.Duration{}
	var mu sync.Mutex
	tools := NewTools(base, NewHTTPClient())
	tools.sleep = func(_ context.Context, d time.Duration) error {
		mu.Lock()
		defer mu.Unlock()
		*waits = append(*waits, d)
		return nil
	}
	tools.now = func() time.Time { return time.Unix(0, 0) }
	return tools, waits
}

func (t *Tools) clientFor(token string) *Client {
	return &Client{gateway: t.gateway, token: token, http: t.http, sleep: t.sleep, now: t.now}
}

func TestClient_ConcurrentRequestsAndRetriesKeepTheirOwnToken(t *testing.T) {
	var mu sync.Mutex
	headers := map[string][]string{}
	tools, _ := newTestTools(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		headers[r.URL.Path] = append(headers[r.URL.Path], r.Header.Get("Authorization"))
		first := len(headers[r.URL.Path]) == 1
		mu.Unlock()
		if first {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		_, _ = w.Write([]byte(`{"data":[]}`))
	}))

	var wg sync.WaitGroup
	for _, user := range []string{"1", "2"} {
		wg.Go(func() {
			if _, err := tools.clientFor("token-"+user).Request(context.Background(), "/api/channel/teams/"+user+"/channels", "workspace:read", nil); err != nil {
				t.Error(err)
			}
		})
	}
	wg.Wait()
	want := map[string][]string{
		"/api/channel/teams/1/channels": {"Bearer token-1", "Bearer token-1"},
		"/api/channel/teams/2/channels": {"Bearer token-2", "Bearer token-2"},
	}
	if !reflect.DeepEqual(headers, want) {
		t.Fatalf("headers = %v", headers)
	}
}

func TestClient_Unauthorized_AsksToReconnectWithoutRetry(t *testing.T) {
	gateway := &fakeGateway{respond: func(_ int, _ *http.Request, w http.ResponseWriter) { w.WriteHeader(http.StatusUnauthorized) }}
	tools, _ := newTestTools(t, gateway)
	_, err := tools.clientFor("token").Request(context.Background(), "/api/team/teams", "workspace:read", nil)
	if err == nil || !strings.Contains(err.Error(), "Reconnect to cowork") || len(gateway.requests) != 1 {
		t.Fatalf("err=%v requests=%d", err, len(gateway.requests))
	}
}

func TestClient_Forbidden_ReportsOnlyKnownTeamPolicies(t *testing.T) {
	cases := map[string]string{
		`{"data":{"reason":"TEAM_AGENT_ACCESS_DISABLED"}}`: "disabled agent access",
		`{"data":{"reason":"TEAM_AGENT_WRITE_DISABLED"}}`:  "disabled agent writes",
		`{"data":{"reason":"UNKNOWN"}}`:                    "Required scope: chat:write",
		`{"reason":"TEAM_AGENT_WRITE_DISABLED"}`:           "Required scope: chat:write",
		`not json`:                                         "Required scope: chat:write",
	}
	for body, want := range cases {
		tools, _ := newTestTools(t, http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
			w.WriteHeader(http.StatusForbidden)
			_, _ = w.Write([]byte(body))
		}))
		_, err := tools.clientFor("token").Request(context.Background(), messagesPath(2), "chat:write", map[string]any{})
		if err == nil || !strings.Contains(err.Error(), want) {
			t.Fatalf("body %s: got %v", body, err)
		}
	}
}

func TestClient_RateLimit_UsesRetryAfterAndStopsAfterBoundedRetries(t *testing.T) {
	gateway := &fakeGateway{respond: func(n int, _ *http.Request, w http.ResponseWriter) {
		if n == 1 {
			w.Header().Set("Retry-After", time.Unix(2, 0).UTC().Format(http.TimeFormat))
			w.WriteHeader(http.StatusTooManyRequests)
			return
		}
		if n == 2 {
			w.WriteHeader(http.StatusTooManyRequests)
			return
		}
		_, _ = w.Write([]byte(`{"data":[]}`))
	}}
	tools, waits := newTestTools(t, gateway)
	if _, err := tools.clientFor("token").Request(context.Background(), "/api/team/teams", "workspace:read", nil); err != nil {
		t.Fatal(err)
	}
	if want := []time.Duration{2 * time.Second, 6 * time.Second}; !reflect.DeepEqual(*waits, want) {
		t.Fatalf("waits = %v", *waits)
	}

	persistent := &fakeGateway{respond: func(_ int, _ *http.Request, w http.ResponseWriter) {
		w.Header().Set("Retry-After", "3")
		w.WriteHeader(http.StatusTooManyRequests)
	}}
	tools, waits = newTestTools(t, persistent)
	_, err := tools.clientFor("token").Request(context.Background(), "/api/team/teams", "workspace:read", nil)
	if err == nil || !strings.Contains(err.Error(), "HTTP 429") || len(persistent.requests) != 3 {
		t.Fatalf("err=%v requests=%d", err, len(persistent.requests))
	}
	if want := []time.Duration{3 * time.Second, 3 * time.Second}; !reflect.DeepEqual(*waits, want) {
		t.Fatalf("waits = %v", *waits)
	}
}

func TestClient_UnreachableGateway_ReportsUnknownOutcome(t *testing.T) {
	tools, waits := newTestTools(t, http.NotFoundHandler())
	tools.gateway, _ = url.Parse("http://127.0.0.1:1")
	_, err := tools.clientFor("token").Request(context.Background(), messagesPath(2), "chat:write", map[string]any{})
	if err == nil || !strings.Contains(err.Error(), "outcome is unknown") {
		t.Fatalf("got %v", err)
	}
	if want := []time.Duration{500 * time.Millisecond, time.Second}; !reflect.DeepEqual(*waits, want) {
		t.Fatalf("waits = %v", *waits)
	}
}
