package middleware

import (
	"log/slog"
	"net/http"
	"runtime"
	"runtime/debug"

	chimiddleware "github.com/go-chi/chi/v5/middleware"
)

// Recoverer replaces chi's Recoverer, which prints a plain-text stack to stderr, with one JSON error log.
func Recoverer(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer func() {
			rec := recover()
			if rec == nil {
				return
			}
			if rec == http.ErrAbortHandler {
				panic(rec)
			}
			exceptionType := "GoPanic"
			if _, ok := rec.(runtime.Error); ok {
				exceptionType = "GoRuntimeError"
			}
			slog.Error("panic recovered",
				"method", r.Method,
				"path", r.URL.Path,
				"request_id", chimiddleware.GetReqID(r.Context()),
				"panic", rec,
				"exception_type", exceptionType,
				"stack_trace", string(debug.Stack()),
			)
			if r.Header.Get("Connection") != "Upgrade" {
				w.WriteHeader(http.StatusInternalServerError)
			}
		}()
		next.ServeHTTP(w, r)
	})
}
