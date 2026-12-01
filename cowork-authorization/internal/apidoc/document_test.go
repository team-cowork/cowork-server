package apidoc

import "testing"

func TestDocumentIsValid(t *testing.T) {
	t.Parallel()

	if _, err := NewHandler(); err != nil {
		t.Fatalf("NewHandler() error = %v", err)
	}
	for _, path := range []string{
		"/.well-known/oauth-authorization-server", "/oauth/authorize", "/oauth/token",
		"/oauth/consent-requests/{id}", "/oauth/consent-requests/{id}/approve", "/oauth/consent-requests/{id}/deny",
		"/oauth/consents", "/oauth/consents/{id}", "/auth/agent-tokens/exchange",
	} {
		if Document().Paths.Value(path) == nil {
			t.Errorf("document has no path %s", path)
		}
	}
}
