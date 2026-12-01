package service

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/cowork/authorization/internal/domain"
)

const (
	clientMetadataTimeout    = 5 * time.Second
	maxClientMetadataBytes   = 64 * 1024
	maxClientNameRuneCount   = 200
	clientMetadataCacheTTL   = 5 * time.Minute
	maxClientMetadataEntries = 128
)

type lookupNetIPFunc func(ctx context.Context, network, host string) ([]netip.Addr, error)
type dialContextFunc func(ctx context.Context, network, address string) (net.Conn, error)

// ClientMetadataFetcher fetches Client ID Metadata Documents without reaching internal networks.
// It resolves the host itself, rejects the request unless every address is public, and dials the checked
// address, so a DNS answer that changes between the check and the connection cannot redirect it.
type ClientMetadataFetcher struct {
	client *http.Client
	now    func() time.Time
	mu     sync.Mutex
	cache  map[string]cachedClientMetadata
}

type cachedClientMetadata struct {
	metadata  OAuthClientMetadata
	expiresAt time.Time
}

func NewClientMetadataFetcher() *ClientMetadataFetcher {
	dialer := &net.Dialer{Timeout: clientMetadataTimeout}
	return newClientMetadataFetcher(net.DefaultResolver.LookupNetIP, dialer.DialContext, nil)
}

func newClientMetadataFetcher(lookup lookupNetIPFunc, dial dialContextFunc, tlsConfig *tls.Config) *ClientMetadataFetcher {
	transport := &http.Transport{
		// No proxy: a proxy would resolve the host itself and bypass the address checks.
		Proxy:                 nil,
		DialContext:           publicOnlyDialer(lookup, dial),
		TLSClientConfig:       tlsConfig,
		TLSHandshakeTimeout:   clientMetadataTimeout,
		ResponseHeaderTimeout: clientMetadataTimeout,
		MaxIdleConns:          10,
		IdleConnTimeout:       30 * time.Second,
	}
	return &ClientMetadataFetcher{
		now:   time.Now,
		cache: make(map[string]cachedClientMetadata),
		client: &http.Client{
			Timeout:   clientMetadataTimeout,
			Transport: transport,
			CheckRedirect: func(*http.Request, []*http.Request) error {
				return http.ErrUseLastResponse
			},
		},
	}
}

func publicOnlyDialer(lookup lookupNetIPFunc, dial dialContextFunc) dialContextFunc {
	return func(ctx context.Context, network, address string) (net.Conn, error) {
		host, port, err := net.SplitHostPort(address)
		if err != nil {
			return nil, err
		}
		addrs, err := lookup(ctx, "ip", host)
		if err != nil {
			return nil, err
		}
		if len(addrs) == 0 {
			return nil, fmt.Errorf("no address for %s", host)
		}
		for _, addr := range addrs {
			if !domain.IsPublicIP(addr) {
				return nil, fmt.Errorf("%s resolves to a non-public address", host)
			}
		}
		var lastErr error
		for _, addr := range addrs {
			conn, err := dial(ctx, network, net.JoinHostPort(addr.Unmap().String(), port))
			if err == nil {
				return conn, nil
			}
			lastErr = err
		}
		return nil, lastErr
	}
}

type clientMetadataDocument struct {
	ClientID                string   `json:"client_id"`
	ClientName              string   `json:"client_name"`
	RedirectURIs            []string `json:"redirect_uris"`
	TokenEndpointAuthMethod string   `json:"token_endpoint_auth_method"`
	GrantTypes              []string `json:"grant_types"`
	ResponseTypes           []string `json:"response_types"`
}

func (f *ClientMetadataFetcher) Fetch(ctx context.Context, clientID string) (*OAuthClientMetadata, error) {
	u, err := domain.ValidateClientIDURL(clientID)
	if err != nil {
		return nil, err
	}
	if metadata := f.cachedMetadata(clientID); metadata != nil {
		return metadata, nil
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	resp, err := f.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("client metadata document returned status %d", resp.StatusCode)
	}
	mediaType, _, err := mime.ParseMediaType(resp.Header.Get("Content-Type"))
	if err != nil || mediaType != "application/json" {
		return nil, errors.New("client metadata document is not application/json")
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, maxClientMetadataBytes+1))
	if err != nil {
		return nil, err
	}
	if len(body) > maxClientMetadataBytes {
		return nil, errors.New("client metadata document is too large")
	}
	var document clientMetadataDocument
	if err := json.Unmarshal(body, &document); err != nil {
		return nil, fmt.Errorf("client metadata document is not valid JSON: %w", err)
	}
	metadata, err := validateClientMetadata(document, clientID, u)
	if err == nil && !hasNoStore(resp.Header.Values("Cache-Control")) {
		f.cacheMetadata(*metadata)
	}
	return metadata, err
}

func hasNoStore(headers []string) bool {
	for _, header := range headers {
		for directive := range strings.SplitSeq(header, ",") {
			name, _, _ := strings.Cut(directive, "=")
			if strings.EqualFold(strings.TrimSpace(name), "no-store") {
				return true
			}
		}
	}
	return false
}

func (f *ClientMetadataFetcher) cachedMetadata(clientID string) *OAuthClientMetadata {
	f.mu.Lock()
	defer f.mu.Unlock()

	entry, ok := f.cache[clientID]
	if !ok || !entry.expiresAt.After(f.now()) {
		return nil
	}
	entry.metadata.RedirectURIs = slices.Clone(entry.metadata.RedirectURIs)
	return &entry.metadata
}

func (f *ClientMetadataFetcher) cacheMetadata(metadata OAuthClientMetadata) {
	metadata.RedirectURIs = slices.Clone(metadata.RedirectURIs)
	f.mu.Lock()
	defer f.mu.Unlock()

	now := f.now()
	if len(f.cache) >= maxClientMetadataEntries {
		var oldestID string
		var oldestExpiry time.Time
		for id, entry := range f.cache {
			if !entry.expiresAt.After(now) {
				delete(f.cache, id)
			} else if oldestID == "" || entry.expiresAt.Before(oldestExpiry) {
				oldestID, oldestExpiry = id, entry.expiresAt
			}
		}
		if _, exists := f.cache[metadata.ClientID]; !exists && len(f.cache) >= maxClientMetadataEntries {
			delete(f.cache, oldestID)
		}
	}
	f.cache[metadata.ClientID] = cachedClientMetadata{metadata: metadata, expiresAt: now.Add(clientMetadataCacheTTL)}
}

func validateClientMetadata(document clientMetadataDocument, clientID string, u *url.URL) (*OAuthClientMetadata, error) {
	if document.ClientID != clientID {
		return nil, errors.New("client metadata document client_id does not match")
	}
	if len(document.RedirectURIs) == 0 {
		return nil, errors.New("client metadata document has no redirect_uris")
	}
	for _, raw := range document.RedirectURIs {
		if !domain.ValidateRedirectURI(raw) {
			return nil, errors.New("client metadata document has an invalid redirect_uri")
		}
	}
	if document.TokenEndpointAuthMethod != "" && document.TokenEndpointAuthMethod != "none" {
		return nil, errors.New("client metadata document must use token_endpoint_auth_method none")
	}
	if len(document.GrantTypes) > 0 && !slices.Contains(document.GrantTypes, "authorization_code") {
		return nil, errors.New("client metadata document does not allow authorization_code")
	}
	if len(document.ResponseTypes) > 0 && !slices.Contains(document.ResponseTypes, "code") {
		return nil, errors.New("client metadata document does not allow response type code")
	}
	name := strings.TrimSpace(document.ClientName)
	if utf8.RuneCountInString(name) > maxClientNameRuneCount {
		return nil, errors.New("client metadata document client_name is too long")
	}
	if name == "" {
		name = u.Host
	}
	return &OAuthClientMetadata{ClientID: clientID, ClientName: name, RedirectURIs: document.RedirectURIs}, nil
}
