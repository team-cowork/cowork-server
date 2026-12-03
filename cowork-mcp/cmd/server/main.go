package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"github.com/modelcontextprotocol/go-sdk/auth"
	"github.com/modelcontextprotocol/go-sdk/mcp"
	"github.com/modelcontextprotocol/go-sdk/oauthex"

	"github.com/cowork/cowork-mcp/internal/cowork"
)

const version = "0.0"

const (
	mcpPath      = "/mcp"
	metadataPath = "/.well-known/oauth-protected-resource" + mcpPath
)

func configuredURL(name, path string) (*url.URL, error) {
	value, err := url.Parse(os.Getenv(name))
	host := ""
	if err == nil {
		host = value.Hostname()
	}
	local := host == "localhost" || host == "127.0.0.1" || host == "::1"
	secure := err == nil && (value.Scheme == "https" || (local && value.Scheme == "http"))
	if !secure || value.Host == "" ||
		value.User != nil || value.Path != path || value.RawQuery != "" || value.Fragment != "" {
		return nil, fmt.Errorf("set %s to an HTTPS URL with path %q; loopback HTTP is allowed for local testing or the gateway mesh", name, path)
	}
	return value, nil
}

type config struct {
	gateway, issuer, resource *url.URL
	port                      string
}

func loadConfig() (config, error) {
	gateway, err := configuredURL("COWORK_API_URL", "/")
	if err != nil {
		return config{}, err
	}
	issuer, err := configuredURL("PUBLIC_API_BASE_URL", "/")
	if err != nil {
		return config{}, err
	}
	resource, err := configuredURL("MCP_RESOURCE_URL", mcpPath)
	if err != nil {
		return config{}, err
	}
	if resource.Scheme != issuer.Scheme || resource.Host != issuer.Host {
		return config{}, errors.New("MCP_RESOURCE_URL must use the public gateway origin")
	}
	port := os.Getenv("PORT")
	if number, err := strconv.Atoi(port); err != nil || number < 1 || number > 65535 {
		return config{}, errors.New("set PORT to a valid TCP port")
	}
	return config{gateway, issuer, resource, port}, nil
}

// guard rejects browser requests from other origins and keeps MCP responses out of caches.
func guard(origin string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		if value := r.Header.Get("Origin"); value != "" && value != origin {
			http.Error(w, "Origin not allowed.", http.StatusForbidden)
			return
		}
		next.ServeHTTP(w, r)
	})
}

func newHandler(cfg config, client *http.Client) http.Handler {
	issuer := cfg.issuer.Scheme + "://" + cfg.issuer.Host
	resource := cfg.resource.String()
	server := cowork.NewTools(cfg.gateway, client).NewServer(version)
	mcpHandler := mcp.NewStreamableHTTPHandler(func(*http.Request) *mcp.Server { return server },
		&mcp.StreamableHTTPOptions{Stateless: true, JSONResponse: true})
	verifier := cowork.NewTokenVerifier(cfg.gateway, issuer, resource, client, time.Now)
	requireToken := auth.RequireBearerToken(verifier, &auth.RequireBearerTokenOptions{
		ResourceMetadataURL: issuer + metadataPath,
	})

	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusOK) })
	mux.Handle(metadataPath, auth.ProtectedResourceMetadataHandler(&oauthex.ProtectedResourceMetadata{
		Resource:               resource,
		AuthorizationServers:   []string{issuer},
		ScopesSupported:        []string{"workspace:read", "chat:read", "chat:write"},
		BearerMethodsSupported: []string{"header"},
	}))
	mux.Handle(mcpPath, guard(issuer, requireToken(mcpHandler)))
	return mux
}

func main() {
	cfg, err := loadConfig()
	if err != nil {
		slog.Error("config load failed", "err", err)
		os.Exit(1)
	}
	srv := &http.Server{
		Addr:              ":" + cfg.port,
		Handler:           newHandler(cfg, cowork.NewHTTPClient()),
		ReadHeaderTimeout: 10 * time.Second,
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	serverErr := make(chan error, 1)
	go func() {
		slog.Info("cowork-mcp starting", "port", cfg.port)
		if err := srv.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
			serverErr <- err
		}
	}()

	exitCode := 0
	select {
	case <-ctx.Done():
		slog.Info("shutting down")
	case err := <-serverErr:
		slog.Error("server error", "err", err)
		exitCode = 1
	}
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil {
		slog.Error("server shutdown error", "err", err)
	}
	if exitCode != 0 {
		os.Exit(exitCode)
	}
}
