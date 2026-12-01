package handler

import (
	"errors"
	"log/slog"
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"

	"github.com/cowork/authorization/internal/service"
)

const maxOAuthTokenRequestBytes = 16 * 1024

// MCPOAuthHandler is the authorization server for MCP clients. Gateway leaves the metadata, authorize and
// token responses unwrapped and rejects agent JWTs on the consent routes.
type MCPOAuthHandler struct {
	mcpOAuthSvc *service.MCPOAuthService
}

func NewMCPOAuthHandler(mcpOAuthSvc *service.MCPOAuthService) *MCPOAuthHandler {
	return &MCPOAuthHandler{mcpOAuthSvc: mcpOAuthSvc}
}

func (h *MCPOAuthHandler) Register(router gin.IRouter) {
	router.GET("/.well-known/oauth-authorization-server", h.Metadata)
	oauth := router.Group("/oauth")
	oauth.GET("/authorize", h.Authorize)
	oauth.POST("/token", h.Token)
	oauth.GET("/consent-requests/:id", RequireUserID(), h.ConsentRequest)
	oauth.POST("/consent-requests/:id/approve", RequireUserID(), h.Approve)
	oauth.POST("/consent-requests/:id/deny", RequireUserID(), h.Deny)
	oauth.GET("/consents", RequireUserID(), h.ListConsents)
	oauth.DELETE("/consents/:id", RequireUserID(), h.RevokeConsent)
}

func (h *MCPOAuthHandler) Metadata(c *gin.Context) {
	c.JSON(http.StatusOK, h.mcpOAuthSvc.Metadata())
}

func (h *MCPOAuthHandler) Authorize(c *gin.Context) {
	c.Header("Cache-Control", "no-store")
	location, err := h.mcpOAuthSvc.Authorize(c.Request.Context(), c.Request.URL.Query())
	if err != nil {
		writeOAuthError(c, "Start MCP OAuth authorization", err)
		return
	}
	c.Redirect(http.StatusFound, location)
}

func (h *MCPOAuthHandler) Token(c *gin.Context) {
	c.Header("Cache-Control", "no-store")
	c.Header("Pragma", "no-cache")
	c.Request.Body = http.MaxBytesReader(c.Writer, c.Request.Body, maxOAuthTokenRequestBytes)
	if err := c.Request.ParseForm(); err != nil {
		c.JSON(http.StatusBadRequest, service.OAuthError{Code: "invalid_request", Description: "request body is invalid"})
		return
	}
	tokens, err := h.mcpOAuthSvc.Token(c.Request.Context(), c.Request.PostForm)
	if err != nil {
		writeOAuthError(c, "Issue MCP OAuth token", err)
		return
	}
	c.JSON(http.StatusOK, tokens)
}

func writeOAuthError(c *gin.Context, action string, err error) {
	var oauthErr *service.OAuthError
	if errors.As(err, &oauthErr) {
		c.JSON(http.StatusBadRequest, oauthErr)
		return
	}
	slog.Error(action, "err", err)
	c.JSON(http.StatusServiceUnavailable, service.OAuthError{
		Code: "temporarily_unavailable", Description: "authorization server is temporarily unavailable",
	})
}

func (h *MCPOAuthHandler) ConsentRequest(c *gin.Context) {
	c.Header("Cache-Control", "no-store")
	request, err := h.mcpOAuthSvc.ConsentRequest(c.Request.Context(), c.Param("id"))
	if err != nil {
		writeConsentRequestError(c, "Find MCP OAuth consent request", err)
		return
	}
	c.JSON(http.StatusOK, request)
}

func (h *MCPOAuthHandler) Approve(c *gin.Context) {
	c.Header("Cache-Control", "no-store")
	redirectURL, err := h.mcpOAuthSvc.Approve(c.Request.Context(), c.GetInt64(userIDKey), c.Param("id"))
	if err != nil {
		writeConsentRequestError(c, "Approve MCP OAuth consent request", err)
		return
	}
	c.JSON(http.StatusOK, gin.H{"redirect_url": redirectURL})
}

func (h *MCPOAuthHandler) Deny(c *gin.Context) {
	c.Header("Cache-Control", "no-store")
	redirectURL, err := h.mcpOAuthSvc.Deny(c.Request.Context(), c.Param("id"))
	if err != nil {
		writeConsentRequestError(c, "Deny MCP OAuth consent request", err)
		return
	}
	c.JSON(http.StatusOK, gin.H{"redirect_url": redirectURL})
}

func writeConsentRequestError(c *gin.Context, action string, err error) {
	switch {
	case errors.Is(err, service.ErrConsentRequestNotFound):
		c.JSON(http.StatusNotFound, gin.H{"error": "consent request not found or expired"})
	case errors.Is(err, service.ErrConsentRequestAlreadyProcessed):
		c.JSON(http.StatusConflict, gin.H{"error": "consent request already processed"})
	default:
		slog.Error(action, "err", err)
		c.JSON(http.StatusServiceUnavailable, gin.H{"error": "authentication temporarily unavailable"})
	}
}

func (h *MCPOAuthHandler) ListConsents(c *gin.Context) {
	consents, err := h.mcpOAuthSvc.ListConsents(c.Request.Context(), c.GetInt64(userIDKey))
	if err != nil {
		slog.Error("List MCP OAuth consents", "err", err)
		c.JSON(http.StatusServiceUnavailable, gin.H{"error": "authentication temporarily unavailable"})
		return
	}
	c.JSON(http.StatusOK, consents)
}

func (h *MCPOAuthHandler) RevokeConsent(c *gin.Context) {
	id, err := strconv.ParseInt(c.Param("id"), 10, 64)
	if err != nil || id < 1 {
		c.JSON(http.StatusBadRequest, gin.H{"error": "invalid consent id"})
		return
	}
	err = h.mcpOAuthSvc.RevokeConsent(c.Request.Context(), c.GetInt64(userIDKey), id)
	if errors.Is(err, service.ErrOAuthConsentNotFound) {
		c.JSON(http.StatusNotFound, gin.H{"error": "consent not found"})
		return
	}
	if err != nil {
		slog.Error("Revoke MCP OAuth consent", "err", err)
		c.JSON(http.StatusServiceUnavailable, gin.H{"error": "authentication temporarily unavailable"})
		return
	}
	c.Status(http.StatusNoContent)
}
