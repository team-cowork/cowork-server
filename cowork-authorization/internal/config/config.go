package config

import (
	"fmt"
	"net"
	"net/url"
	"os"
	"strings"
	"time"

	mysqlDriver "github.com/go-sql-driver/mysql"

	"github.com/cowork/authorization/internal/domain"
)

const (
	ProviderCommandTopic          = "user.identity.command.v4"
	ProviderResultTopic           = "user.identity.result.v2"
	ProviderResultGroup           = "cowork-authorization.user-identity-result.v2"
	ProviderResultDLT             = ProviderResultTopic + "-dlt"
	defaultJWTAccessExpire        = "30m"
	defaultJWTAgentAccessExpire   = "10m"
	defaultJWTRefreshExpire       = "2160h"
	defaultIdentityCommandTimeout = "5s"
)

type AppConfig struct {
	DevAccounts   DevAccounts
	KafkaSecurity KafkaSecurity
	Port          string

	DBDSN string

	DataGSMClientID         string
	DataGSMAuthorizationURL string
	DataGSMResourceURL      string
	DataGSMRedirectURIs     []string
	DataGSMWebhookSecret    string
	GitHubClientID          string
	GitHubClientSecret      string
	GitHubRedirectURIs      []string
	RedisHost               string
	RedisPort               string

	KafkaBootstrapServers       string
	KafkaTopicUserSync          string
	KafkaIdentityCommandTimeout time.Duration
	KafkaTopicUserPresence      string

	JWTSecret            string
	JWTAccessExpire      time.Duration
	JWTAgentAccessExpire time.Duration
	JWTRefreshExpire     time.Duration

	// PublicAPIBaseURL is the MCP OAuth issuer. MCP OAuth stays off while it is empty.
	PublicAPIBaseURL string
	MCPResourceURL   string
	OAuthConsentURL  string
}

func Load() (*AppConfig, error) {
	security, err := loadKafkaSecurity()
	if err != nil {
		return nil, err
	}
	accessExpire, err := time.ParseDuration(getEnvOrDefault("JWT_ACCESS_EXPIRE", defaultJWTAccessExpire))
	if err != nil {
		return nil, fmt.Errorf("invalid JWT_ACCESS_EXPIRE: %w", err)
	}
	agentAccessExpire, err := parseJWTAgentAccessExpire(os.Getenv("JWT_AGENT_ACCESS_EXPIRE"))
	if err != nil {
		return nil, err
	}
	refreshExpire, err := time.ParseDuration(getEnvOrDefault("JWT_REFRESH_EXPIRE", defaultJWTRefreshExpire))
	if err != nil {
		return nil, fmt.Errorf("invalid JWT_REFRESH_EXPIRE: %w", err)
	}
	identityCommandTimeout, err := time.ParseDuration(getEnvOrDefault("KAFKA_IDENTITY_COMMAND_TIMEOUT", defaultIdentityCommandTimeout))
	if err != nil || identityCommandTimeout <= 0 {
		return nil, fmt.Errorf("invalid KAFKA_IDENTITY_COMMAND_TIMEOUT")
	}
	cfg := &AppConfig{
		KafkaSecurity:               security,
		Port:                        getEnvOrDefault("PORT", "8081"),
		DataGSMClientID:             os.Getenv("DATAGSM_CLIENT_ID"),
		DataGSMAuthorizationURL:     getEnvOrDefault("DATAGSM_AUTHORIZATION_BASE_URL", "https://oauth.authorization.datagsm.kr"),
		DataGSMResourceURL:          getEnvOrDefault("DATAGSM_RESOURCE_BASE_URL", "https://oauth.resource.datagsm.kr"),
		DataGSMWebhookSecret:        os.Getenv("DATAGSM_WEBHOOK_SECRET"),
		RedisHost:                   os.Getenv("REDIS_HOST"),
		RedisPort:                   os.Getenv("REDIS_PORT"),
		KafkaBootstrapServers:       os.Getenv("KAFKA_BOOTSTRAP_SERVERS"),
		KafkaTopicUserSync:          getEnvOrDefault("KAFKA_TOPIC_USER_SYNC", "user.data.sync"),
		KafkaIdentityCommandTimeout: identityCommandTimeout,
		KafkaTopicUserPresence:      getEnvOrDefault("KAFKA_TOPIC_USER_PRESENCE", "user.presence.event"),
		JWTSecret:                   os.Getenv("JWT_SECRET"),
		JWTAccessExpire:             accessExpire,
		JWTAgentAccessExpire:        agentAccessExpire,
		JWTRefreshExpire:            refreshExpire,
	}
	cfg.DevAccounts, err = ParseDevAccounts(os.Getenv("DEV_SIGNIN_ACCOUNTS"))
	if err != nil {
		return nil, err
	}
	cfg.DataGSMRedirectURIs, err = parseRedirectURIs("DATAGSM_REDIRECT_URIS", os.Getenv("DATAGSM_REDIRECT_URIS"))
	if err != nil {
		return nil, err
	}
	if err := cfg.loadGitHubLogin(); err != nil {
		return nil, err
	}
	if err := cfg.loadMCPOAuth(); err != nil {
		return nil, err
	}
	cfg.DBDSN, err = mysqlDSN()
	if err != nil {
		return nil, err
	}
	for name, value := range map[string]string{
		"JWT_SECRET":              cfg.JWTSecret,
		"DATAGSM_CLIENT_ID":       cfg.DataGSMClientID,
		"DATAGSM_WEBHOOK_SECRET":  cfg.DataGSMWebhookSecret,
		"REDIS_HOST":              cfg.RedisHost,
		"REDIS_PORT":              cfg.RedisPort,
		"KAFKA_BOOTSTRAP_SERVERS": cfg.KafkaBootstrapServers,
	} {
		if value == "" {
			return nil, fmt.Errorf("required configuration %q is not set", name)
		}
	}
	return cfg, nil
}

// loadGitHubLogin enables GitHub login only when the client ID, secret, and callbacks are all set.
func (cfg *AppConfig) loadGitHubLogin() error {
	cfg.GitHubClientID = os.Getenv("GITHUB_LOGIN_CLIENT_ID")
	cfg.GitHubClientSecret = os.Getenv("GITHUB_LOGIN_CLIENT_SECRET")
	redirects := os.Getenv("GITHUB_LOGIN_REDIRECT_URIS")
	if cfg.GitHubClientID == "" && cfg.GitHubClientSecret == "" && strings.TrimSpace(redirects) == "" {
		return nil
	}
	if cfg.GitHubClientID == "" || cfg.GitHubClientSecret == "" {
		return fmt.Errorf("GITHUB_LOGIN_CLIENT_ID and GITHUB_LOGIN_CLIENT_SECRET must be set together")
	}
	var err error
	cfg.GitHubRedirectURIs, err = parseRedirectURIs("GITHUB_LOGIN_REDIRECT_URIS", redirects)
	return err
}

// loadMCPOAuth reads the MCP OAuth authorization server settings.
func (cfg *AppConfig) loadMCPOAuth() error {
	if raw := os.Getenv("PUBLIC_API_BASE_URL"); raw != "" {
		u, err := url.Parse(raw)
		if err != nil || u.Host == "" || u.User != nil || u.RawQuery != "" || u.ForceQuery || u.Fragment != "" ||
			strings.Contains(raw, "#") || (u.Scheme != "https" && !domain.IsLoopbackHTTPURL(u)) {
			return fmt.Errorf("PUBLIC_API_BASE_URL must be an HTTPS or loopback HTTP URL without credentials, query or fragment")
		}
		cfg.PublicAPIBaseURL = strings.TrimRight(raw, "/")
	}
	resource := os.Getenv("MCP_RESOURCE_URL")
	if resource == "" && cfg.PublicAPIBaseURL != "" {
		resource = cfg.PublicAPIBaseURL + "/mcp"
	}
	if resource != "" {
		canonical, err := domain.CanonicalizeResourceURI(resource)
		if err != nil {
			return fmt.Errorf("MCP_RESOURCE_URL: %w", err)
		}
		cfg.MCPResourceURL = canonical
	}
	consent := getEnvOrDefault("OAUTH_CONSENT_URL", "cowork://oauth/consent")
	u, err := url.Parse(consent)
	if err != nil || u.Host == "" || u.User != nil || u.RawQuery != "" || u.ForceQuery || u.Fragment != "" ||
		strings.Contains(consent, "#") || (u.Scheme != "cowork" && u.Scheme != "https" && !domain.IsLoopbackHTTPURL(u)) {
		return fmt.Errorf("OAUTH_CONSENT_URL must be a cowork, HTTPS or loopback HTTP URL without credentials, query or fragment")
	}
	cfg.OAuthConsentURL = consent
	return nil
}

func parseRedirectURIs(name, raw string) ([]string, error) {
	var result []string
	seen := make(map[string]bool)
	for _, value := range strings.Split(raw, ",") {
		value = strings.TrimSpace(value)
		if value == "" {
			continue
		}
		u, err := url.Parse(value)
		if err != nil || u.Scheme == "" || u.Host == "" || u.User != nil || u.Fragment != "" || u.RawQuery != "" ||
			(u.Scheme == "http" && u.Hostname() != "localhost" && !net.ParseIP(u.Hostname()).IsLoopback()) ||
			(u.Scheme != "https" && u.Scheme != "http" && u.Scheme != "cowork") {
			return nil, fmt.Errorf("%s must contain registered HTTPS, loopback HTTP, or cowork callback URLs", name)
		}
		if !seen[value] {
			result = append(result, value)
			seen[value] = true
		}
	}
	if len(result) == 0 {
		return nil, fmt.Errorf("%s must contain at least one registered callback URL", name)
	}
	return result, nil
}

func parseJWTAgentAccessExpire(raw string) (time.Duration, error) {
	if raw == "" {
		raw = defaultJWTAgentAccessExpire
	}
	d, err := time.ParseDuration(raw)
	if err != nil || d <= 0 {
		return 0, fmt.Errorf("invalid JWT_AGENT_ACCESS_EXPIRE")
	}
	return d, nil
}

func getEnvOrDefault(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}

// mysqlDSN uses UTC so DATETIME(6) session and presence versions are deterministic on
// developer hosts and production containers. loc controls go-sql-driver encoding/scanning
// while time_zone controls MySQL defaults and comparisons such as CURRENT_TIMESTAMP.
func mysqlDSN() (string, error) {
	for _, key := range []string{"DB_HOST", "DB_PORT", "DB_NAME", "DB_USERNAME", "DB_PASSWORD"} {
		if os.Getenv(key) == "" {
			return "", fmt.Errorf("required configuration %q is not set", key)
		}
	}
	cfg := mysqlDriver.NewConfig()
	cfg.User = os.Getenv("DB_USERNAME")
	cfg.Passwd = os.Getenv("DB_PASSWORD")
	cfg.Net = "tcp"
	cfg.Addr = net.JoinHostPort(os.Getenv("DB_HOST"), os.Getenv("DB_PORT"))
	cfg.DBName = os.Getenv("DB_NAME")
	cfg.ParseTime = true
	cfg.Loc = time.UTC
	cfg.Params = map[string]string{"time_zone": "'+00:00'"}
	if err := cfg.Apply(mysqlDriver.Charset("utf8mb4", "")); err != nil {
		return "", err
	}
	return cfg.FormatDSN(), nil
}
