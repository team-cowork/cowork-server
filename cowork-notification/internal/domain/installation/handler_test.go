package installation_test

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"

	"github.com/cowork/cowork-notification/internal/domain/installation"
	"github.com/cowork/cowork-notification/internal/middleware"
)

type stubInstallationService struct {
	installation.InstallationService
}

func (stubInstallationService) RegisterInstallation(context.Context, int64, string, string) error {
	return nil
}

func registerInstallation(body string) int {
	h := installation.NewHandler(stubInstallationService{})
	req := httptest.NewRequest(http.MethodPost, "/", strings.NewReader(body))
	req.Header.Set("X-User-Id", "1")
	rec := httptest.NewRecorder()
	middleware.ExtractAuthUser(http.HandlerFunc(h.RegisterInstallation)).ServeHTTP(rec, req)
	return rec.Code
}

func TestRegisterInstallation_BodyHandling(t *testing.T) {
	valid := `{"fid":"f","platform":"ios"}`
	assert.Equal(t, http.StatusCreated, registerInstallation(valid+" trailing"))
	assert.Equal(t, http.StatusRequestEntityTooLarge,
		registerInstallation(`{"fid":"`+strings.Repeat("a", 16<<10)+`","platform":"ios"}`))
	assert.Equal(t, http.StatusBadRequest, registerInstallation("{"))
}
