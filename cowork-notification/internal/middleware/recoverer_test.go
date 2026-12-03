package middleware

import (
	"bytes"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"testing"
)

func captureLogs(t *testing.T) *bytes.Buffer {
	t.Helper()
	var buf bytes.Buffer
	previous := slog.Default()
	slog.SetDefault(slog.New(slog.NewJSONHandler(&buf, nil)))
	t.Cleanup(func() { slog.SetDefault(previous) })
	return &buf
}

func panicking(value any) http.Handler {
	return http.HandlerFunc(func(http.ResponseWriter, *http.Request) { panic(value) })
}

func TestRecovererLogsPanicAsJSONAndReturns500(t *testing.T) {
	logs := captureLogs(t)
	recorder := httptest.NewRecorder()

	Recoverer(panicking("boom")).ServeHTTP(recorder, httptest.NewRequest(http.MethodGet, "/notifications", nil))

	if recorder.Code != http.StatusInternalServerError {
		t.Fatalf("status = %d, want %d", recorder.Code, http.StatusInternalServerError)
	}
	var entry map[string]any
	if err := json.Unmarshal(logs.Bytes(), &entry); err != nil {
		t.Fatalf("log is not one JSON object: %v: %q", err, logs.String())
	}
	stack, _ := entry["stack_trace"].(string)
	if entry["level"] != "ERROR" || entry["panic"] != "boom" || entry["path"] != "/notifications" || entry["exception_type"] != "GoPanic" || stack == "" {
		t.Fatalf("unexpected log entry: %v", entry)
	}
}

func TestRecovererSeparatesRuntimeErrorsFromExplicitPanics(t *testing.T) {
	logs := captureLogs(t)
	handler := http.HandlerFunc(func(http.ResponseWriter, *http.Request) {
		var values []int
		_ = values[0]
	})
	Recoverer(handler).ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, "/", nil))

	var entry map[string]any
	if err := json.Unmarshal(logs.Bytes(), &entry); err != nil || entry["exception_type"] != "GoRuntimeError" {
		t.Fatalf("unexpected runtime panic log: %s", logs)
	}
}

func TestRecovererKeepsUpgradeResponseUnwritten(t *testing.T) {
	captureLogs(t)
	recorder := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodGet, "/ws", nil)
	req.Header.Set("Connection", "Upgrade")

	Recoverer(panicking("boom")).ServeHTTP(recorder, req)

	if recorder.Code != http.StatusOK || recorder.Flushed {
		t.Fatalf("upgrade response was written: status = %d", recorder.Code)
	}
}

func TestRecovererRepanicsAbortHandler(t *testing.T) {
	captureLogs(t)
	defer func() {
		if rec := recover(); rec != http.ErrAbortHandler {
			t.Fatalf("recovered %v, want http.ErrAbortHandler", rec)
		}
	}()

	Recoverer(panicking(http.ErrAbortHandler)).ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, "/", nil))
}
