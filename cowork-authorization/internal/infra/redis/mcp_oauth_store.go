package redisinfra

import (
	"context"
	"encoding/json"
	"errors"
	"time"

	"github.com/redis/go-redis/v9"

	"github.com/cowork/authorization/internal/service"
)

const (
	mcpOAuthRequestKeyPrefix = "cowork:authorization:mcp-oauth:req:"
	mcpOAuthCodeKeyPrefix    = "cowork:authorization:mcp-oauth:code:"
	// processedConsentRequest replaces a decided request until it expires, so a late lookup
	// can tell an already processed request from an expired one.
	processedConsentRequest = "processed"
)

// consumeConsentRequestScript returns the pending request and replaces it with the processed marker
// in one step, so only one replica can approve or deny it.
var consumeConsentRequestScript = redis.NewScript(`
local value = redis.call('GET', KEYS[1])
if not value then
  return false
end
if value ~= ARGV[1] then
  redis.call('SET', KEYS[1], ARGV[1], 'KEEPTTL')
end
return value
`)

type MCPOAuthStore struct{ client *redis.Client }

func NewMCPOAuthStore(address string) *MCPOAuthStore {
	return &MCPOAuthStore{client: redis.NewClient(&redis.Options{Addr: address, DialTimeout: 3 * time.Second,
		ReadTimeout: 3 * time.Second, WriteTimeout: 3 * time.Second, MaxRetries: -1, ContextTimeoutEnabled: true})}
}

func (s *MCPOAuthStore) Close() error { return s.client.Close() }

func (s *MCPOAuthStore) SaveConsentRequest(
	ctx context.Context,
	id string,
	req service.OAuthConsentRequest,
	ttl time.Duration,
) error {
	return s.saveNew(ctx, mcpOAuthRequestKeyPrefix+id, req, ttl)
}

func (s *MCPOAuthStore) GetConsentRequest(ctx context.Context, id string) (service.OAuthConsentRequest, error) {
	body, err := s.client.Get(ctx, mcpOAuthRequestKeyPrefix+id).Result()
	return decodeConsentRequest(body, err)
}

func (s *MCPOAuthStore) ConsumeConsentRequest(ctx context.Context, id string) (service.OAuthConsentRequest, error) {
	body, err := consumeConsentRequestScript.Run(
		ctx, s.client, []string{mcpOAuthRequestKeyPrefix + id}, processedConsentRequest,
	).Text()
	return decodeConsentRequest(body, err)
}

func decodeConsentRequest(body string, err error) (service.OAuthConsentRequest, error) {
	var req service.OAuthConsentRequest
	if errors.Is(err, redis.Nil) {
		return req, service.ErrConsentRequestNotFound
	}
	if err != nil {
		return req, err
	}
	if body == processedConsentRequest {
		return req, service.ErrConsentRequestAlreadyProcessed
	}
	err = json.Unmarshal([]byte(body), &req)
	return req, err
}

func (s *MCPOAuthStore) SaveAuthorizationCode(
	ctx context.Context,
	codeHash string,
	code service.OAuthAuthorizationCode,
	ttl time.Duration,
) error {
	return s.saveNew(ctx, mcpOAuthCodeKeyPrefix+codeHash, code, ttl)
}

func (s *MCPOAuthStore) TakeAuthorizationCode(ctx context.Context, codeHash string) (service.OAuthAuthorizationCode, error) {
	var code service.OAuthAuthorizationCode
	// GETDEL makes the code single-use across authorization replicas; retries are disabled.
	body, err := s.client.GetDel(ctx, mcpOAuthCodeKeyPrefix+codeHash).Bytes()
	if errors.Is(err, redis.Nil) {
		return code, service.ErrAuthorizationCodeNotFound
	}
	if err != nil {
		return code, err
	}
	err = json.Unmarshal(body, &code)
	return code, err
}

func (s *MCPOAuthStore) saveNew(ctx context.Context, key string, value any, ttl time.Duration) error {
	body, err := json.Marshal(value)
	if err != nil {
		return err
	}
	ok, err := s.client.SetNX(ctx, key, body, ttl).Result()
	if err != nil {
		return err
	}
	if !ok {
		return errors.New("oauth state key already exists")
	}
	return nil
}
