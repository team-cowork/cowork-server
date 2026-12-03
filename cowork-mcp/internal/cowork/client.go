package cowork

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/url"
	"strconv"
	"time"
)

const (
	maxRetries     = 2
	maxWait        = 30 * time.Second
	rateLimitWait  = 6 * time.Second
	requestTimeout = 10 * time.Second
)

// Error is a failure message that is safe to show to the MCP client.
type Error struct{ message string }

func (e *Error) Error() string { return e.message }

func failf(format string, args ...any) *Error { return &Error{fmt.Sprintf(format, args...)} }

// Client calls the cowork API through the gateway with one user's access token.
// Each tool call acts for the requesting user, so the gateway must apply that user's token,
// agent scopes and team policies at request time. A local projection cannot do that.
type Client struct {
	gateway *url.URL
	token   string
	http    *http.Client
	sleep   func(context.Context, time.Duration) error
	now     func() time.Time
}

// NewHTTPClient returns an HTTP client that does not follow redirects, so tokens stay on the gateway.
func NewHTTPClient() *http.Client {
	return &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	}}
}

func sleep(ctx context.Context, d time.Duration) error {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}

func (c *Client) send(ctx context.Context, path string, body []byte) (*http.Response, error) {
	ctx, cancel := context.WithTimeout(ctx, requestTimeout)
	target, err := c.gateway.Parse(path)
	if err != nil {
		cancel()
		return nil, err
	}
	method, reader := http.MethodGet, io.Reader(nil)
	if body != nil {
		method, reader = http.MethodPost, bytes.NewReader(body)
	}
	request, err := http.NewRequestWithContext(ctx, method, target.String(), reader)
	if err != nil {
		cancel()
		return nil, err
	}
	request.Header.Set("Authorization", "Bearer "+c.token)
	if body != nil {
		request.Header.Set("Content-Type", "application/json")
	}
	response, err := c.http.Do(request)
	if err != nil {
		cancel()
		return nil, err
	}
	response.Body = cancelOnClose{response.Body, cancel}
	return response, nil
}

type cancelOnClose struct {
	io.ReadCloser
	cancel context.CancelFunc
}

func (c cancelOnClose) Close() error {
	defer c.cancel()
	return c.ReadCloser.Close()
}

func (c *Client) retryDelay(response *http.Response) time.Duration {
	header := response.Header.Get("Retry-After")
	if seconds, err := strconv.Atoi(header); err == nil && seconds >= 0 {
		return time.Duration(seconds) * time.Second
	}
	if date, err := http.ParseTime(header); err == nil {
		return max(0, date.Sub(c.now()))
	}
	return rateLimitWait
}

// Request sends GET, or POST with a JSON body, and returns the JSON response body.
func (c *Client) Request(ctx context.Context, path, scope string, body any) (json.RawMessage, error) {
	var payload []byte
	if body != nil {
		var err error
		if payload, err = json.Marshal(body); err != nil {
			return nil, err
		}
	}
	for retries := 0; ; {
		response, err := c.send(ctx, path, payload)
		if err != nil {
			if ctx.Err() != nil || retries >= maxRetries {
				return nil, failf("Could not reach cowork. Request outcome is unknown.")
			}
			if err := c.sleep(ctx, backoff(retries)); err != nil {
				return nil, failf("Could not reach cowork. Request outcome is unknown.")
			}
			retries++
			continue
		}
		status := response.StatusCode
		if status >= 200 && status < 300 {
			return readJSON(response)
		}
		if status == http.StatusForbidden {
			return nil, forbidden(response, scope)
		}
		_ = response.Body.Close()
		switch {
		case status == http.StatusUnauthorized:
			return nil, failf("Cowork rejected the access token (HTTP 401). Reconnect to cowork.")
		case status == http.StatusTooManyRequests:
			delay := c.retryDelay(response)
			if retries >= maxRetries || delay > maxWait {
				return nil, failf("Cowork rate limit reached (HTTP 429). Retry after %ds.", int(math.Ceil(delay.Seconds())))
			}
			if err := c.sleep(ctx, delay); err != nil {
				return nil, err
			}
		case retries < maxRetries && (status == 500 || status == 502 || status == 503 || status == 504):
			if err := c.sleep(ctx, backoff(retries)); err != nil {
				return nil, err
			}
		default:
			return nil, failf("Cowork request failed (HTTP %d).", status)
		}
		retries++
	}
}

func backoff(retries int) time.Duration { return 500 * time.Millisecond << retries }

func readJSON(response *http.Response) (json.RawMessage, error) {
	defer func() { _ = response.Body.Close() }()
	var value json.RawMessage
	if err := json.NewDecoder(response.Body).Decode(&value); err != nil {
		return nil, failf("Cowork returned an unreadable response.")
	}
	return value, nil
}

func forbidden(response *http.Response, scope string) error {
	defer func() { _ = response.Body.Close() }()
	var payload struct {
		Data struct {
			Reason string `json:"reason"`
		} `json:"data"`
	}
	_ = json.NewDecoder(response.Body).Decode(&payload)
	switch payload.Data.Reason {
	case "TEAM_AGENT_ACCESS_DISABLED":
		return failf("This team has disabled agent access. Ask a team administrator to allow agent access.")
	case "TEAM_AGENT_WRITE_DISABLED":
		return failf("This team has disabled agent writes. Ask a team administrator to allow agent writes.")
	default:
		return failf("Cowork denied this request (HTTP 403). Required scope: %s. Check the token scope and your cowork permissions.", scope)
	}
}

// parseData decodes the "data" field of a cowork API response into target and checks it.
func parseData(response json.RawMessage, target interface{ valid() bool }) error {
	var envelope struct {
		Data json.RawMessage `json:"data"`
	}
	if json.Unmarshal(response, &envelope) != nil || json.Unmarshal(envelope.Data, target) != nil || !target.valid() {
		return failf("Cowork returned an unexpected API response.")
	}
	return nil
}

func errorMessage(err error) string {
	var coworkErr *Error
	if errors.As(err, &coworkErr) {
		return coworkErr.message
	}
	return "The cowork request failed."
}
