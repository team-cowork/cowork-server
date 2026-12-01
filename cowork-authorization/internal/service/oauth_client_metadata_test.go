package service

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// httptest TLS certificates are valid for example.com.
const testClientID = "https://example.com/oauth/client.json"

// newTestMetadataFetcher resolves every host to the given addresses and connects to the test server
// whatever address the fetcher dials.
func newTestMetadataFetcher(t *testing.T, handler http.HandlerFunc, addrs ...string) (*ClientMetadataFetcher, *atomic.Int32) {
	t.Helper()
	server := httptest.NewTLSServer(handler)
	t.Cleanup(server.Close)
	var dials atomic.Int32
	lookup := func(context.Context, string, string) ([]netip.Addr, error) {
		result := make([]netip.Addr, len(addrs))
		for index, addr := range addrs {
			result[index] = netip.MustParseAddr(addr)
		}
		return result, nil
	}
	dial := func(ctx context.Context, network, _ string) (net.Conn, error) {
		dials.Add(1)
		return (&net.Dialer{}).DialContext(ctx, network, server.Listener.Addr().String())
	}
	tlsConfig := server.Client().Transport.(*http.Transport).TLSClientConfig.Clone()
	return newClientMetadataFetcher(lookup, dial, tlsConfig), &dials
}

func jsonDocument(body string) http.HandlerFunc {
	return func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_, _ = w.Write([]byte(body))
	}
}

func TestClientMetadataFetcherAcceptsValidDocument(t *testing.T) {
	t.Parallel()

	fetcher, _ := newTestMetadataFetcher(t, jsonDocument(`{
		"client_id": "`+testClientID+`",
		"client_name": "  Claude Code  ",
		"redirect_uris": ["http://localhost/callback", "http://127.0.0.1/callback"],
		"token_endpoint_auth_method": "none",
		"grant_types": ["authorization_code", "refresh_token"],
		"response_types": ["code"]
	}`), "93.184.216.34")
	metadata, err := fetcher.Fetch(context.Background(), testClientID)
	if err != nil {
		t.Fatalf("Fetch() error = %v", err)
	}
	if metadata.ClientName != "Claude Code" || len(metadata.RedirectURIs) != 2 || metadata.ClientID != testClientID {
		t.Fatalf("Fetch() = %+v", metadata)
	}

	fetcher, _ = newTestMetadataFetcher(t, jsonDocument(`{"client_id":"`+testClientID+`","redirect_uris":["https://example.com/cb"]}`), "93.184.216.34")
	metadata, err = fetcher.Fetch(context.Background(), testClientID)
	if err != nil || metadata.ClientName != "example.com" {
		t.Fatalf("Fetch() without client_name = %+v, %v; want host as name", metadata, err)
	}
}

func TestClientMetadataFetcherBlocksNonPublicAddresses(t *testing.T) {
	t.Parallel()

	for _, addrs := range [][]string{
		{"127.0.0.1"},
		{"10.0.0.5"},
		{"169.254.169.254"},
		{"100.64.0.1"},
		{"::1"},
		{"fe80::1"},
		{"::ffff:127.0.0.1"},
		{"93.184.216.34", "192.168.0.10"},
	} {
		fetcher, dials := newTestMetadataFetcher(t, jsonDocument(`{}`), addrs...)
		if _, err := fetcher.Fetch(context.Background(), testClientID); err == nil {
			t.Errorf("Fetch() resolving to %v succeeded, want error", addrs)
		}
		if dials.Load() != 0 {
			t.Errorf("Fetch() resolving to %v dialed %d times, want 0", addrs, dials.Load())
		}
	}
}

func TestClientMetadataFetcherRejectsInvalidClientIDWithoutFetching(t *testing.T) {
	t.Parallel()

	fetcher, dials := newTestMetadataFetcher(t, jsonDocument(`{}`), "93.184.216.34")
	for _, clientID := range []string{
		"http://example.com/client.json",
		"https://example.com/",
		"https://127.0.0.1/client.json",
		"https://localhost/client.json",
	} {
		if _, err := fetcher.Fetch(context.Background(), clientID); err == nil {
			t.Errorf("Fetch(%q) succeeded, want error", clientID)
		}
	}
	if dials.Load() != 0 {
		t.Fatalf("Fetch() dialed %d times for invalid client IDs", dials.Load())
	}
}

func TestClientMetadataFetcherRejectsInvalidResponses(t *testing.T) {
	t.Parallel()

	valid := `{"client_id":"` + testClientID + `","redirect_uris":["https://example.com/cb"]}`
	tests := map[string]http.HandlerFunc{
		"redirect": func(w http.ResponseWriter, r *http.Request) {
			http.Redirect(w, r, "https://example.com/other.json", http.StatusFound)
		},
		"not found": func(w http.ResponseWriter, _ *http.Request) {
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusNotFound)
			_, _ = w.Write([]byte(valid))
		},
		"html": func(w http.ResponseWriter, _ *http.Request) {
			w.Header().Set("Content-Type", "text/html")
			_, _ = w.Write([]byte(valid))
		},
		"too large":           jsonDocument(`{"client_id":"` + testClientID + `","redirect_uris":["https://example.com/cb"],"pad":"` + strings.Repeat("a", 64*1024) + `"}`),
		"client_id mismatch":  jsonDocument(`{"client_id":"https://example.com/other.json","redirect_uris":["https://example.com/cb"]}`),
		"no redirect_uris":    jsonDocument(`{"client_id":"` + testClientID + `","redirect_uris":[]}`),
		"fragment redirect":   jsonDocument(`{"client_id":"` + testClientID + `","redirect_uris":["https://example.com/cb#x"]}`),
		"confidential client": jsonDocument(`{"client_id":"` + testClientID + `","redirect_uris":["https://example.com/cb"],"token_endpoint_auth_method":"client_secret_basic"}`),
		"no code grant":       jsonDocument(`{"client_id":"` + testClientID + `","redirect_uris":["https://example.com/cb"],"grant_types":["client_credentials"]}`),
		"no code response":    jsonDocument(`{"client_id":"` + testClientID + `","redirect_uris":["https://example.com/cb"],"response_types":["token"]}`),
		"long client_name":    jsonDocument(`{"client_id":"` + testClientID + `","redirect_uris":["https://example.com/cb"],"client_name":"` + strings.Repeat("가", 201) + `"}`),
		"invalid json":        jsonDocument(`{"client_id":`),
	}
	for name, handler := range tests {
		fetcher, _ := newTestMetadataFetcher(t, handler, "93.184.216.34")
		if _, err := fetcher.Fetch(context.Background(), testClientID); err == nil {
			t.Errorf("%s: Fetch() succeeded, want error", name)
		}
	}
}

func TestPublicOnlyDialerDialsCheckedAddress(t *testing.T) {
	t.Parallel()

	var dialed string
	dialer := publicOnlyDialer(
		func(context.Context, string, string) ([]netip.Addr, error) {
			return []netip.Addr{netip.MustParseAddr("::ffff:93.184.216.34")}, nil
		},
		func(_ context.Context, _, address string) (net.Conn, error) {
			dialed = address
			return nil, errors.New("stop")
		},
	)
	_, _ = dialer(context.Background(), "tcp", "example.com:443")
	if dialed != "93.184.216.34:443" {
		t.Fatalf("dialed %q, want the resolved and checked address", dialed)
	}
}

func TestClientMetadataFetcherCache(t *testing.T) {
	t.Parallel()

	for _, tc := range []struct {
		name         string
		elapsed      time.Duration
		noStore      bool
		wantRequests int32
	}{
		{name: "hit", wantRequests: 1},
		{name: "expired", elapsed: 5 * time.Minute, wantRequests: 3},
		{name: "no-store", noStore: true, wantRequests: 3},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var requests atomic.Int32
			fetcher, _ := newTestMetadataFetcher(t, func(w http.ResponseWriter, r *http.Request) {
				requests.Add(1)
				w.Header().Add("Cache-Control", "max-age=600")
				if tc.noStore {
					w.Header().Add("Cache-Control", "private, No-StOrE")
				}
				jsonDocument(`{"client_id":"`+testClientID+`","redirect_uris":["https://example.com/cb"]}`)(w, r)
			}, "93.184.216.34")

			now := time.Now()
			fetcher.now = func() time.Time { return now }
			for range 3 {
				metadata, err := fetcher.Fetch(context.Background(), testClientID)
				if err != nil || metadata.RedirectURIs[0] != "https://example.com/cb" {
					t.Fatalf("Fetch() = %+v, %v", metadata, err)
				}
				metadata.RedirectURIs[0] = "https://example.com/changed"
				now = now.Add(tc.elapsed)
			}
			if requests.Load() != tc.wantRequests {
				t.Fatalf("requests = %d, want %d", requests.Load(), tc.wantRequests)
			}
		})
	}
}

func TestClientMetadataFetcherEvictsEarliestExpiryAtCapacity(t *testing.T) {
	t.Parallel()

	var requests atomic.Int32
	fetcher, _ := newTestMetadataFetcher(t, func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		jsonDocument(fmt.Sprintf(`{"client_id":"https://example.com%s","redirect_uris":["https://example.com/cb"]}`, r.URL.Path))(w, r)
	}, "93.184.216.34")
	now := time.Now()
	fetcher.now = func() time.Time { return now }

	fetch := func(index int) {
		t.Helper()
		if _, err := fetcher.Fetch(context.Background(), fmt.Sprintf("https://example.com/oauth/%d.json", index)); err != nil {
			t.Fatal(err)
		}
	}
	for i := range maxClientMetadataEntries + 1 {
		fetch(i)
		now = now.Add(time.Millisecond)
	}
	if len(fetcher.cache) != maxClientMetadataEntries {
		t.Fatalf("cache size = %d, want %d", len(fetcher.cache), maxClientMetadataEntries)
	}
	fetch(1)
	fetch(maxClientMetadataEntries)
	if requests.Load() != maxClientMetadataEntries+1 {
		t.Fatalf("expected retained entries to be cache hits, got %d requests", requests.Load())
	}
	fetch(0)
	if requests.Load() != maxClientMetadataEntries+2 {
		t.Fatalf("expected oldest entry to be fetched again, got %d requests", requests.Load())
	}
	now = now.Add(clientMetadataCacheTTL)
	fetch(maxClientMetadataEntries + 1)
	if len(fetcher.cache) != 1 {
		t.Fatalf("cache size after purging expired entries = %d, want 1", len(fetcher.cache))
	}
}
