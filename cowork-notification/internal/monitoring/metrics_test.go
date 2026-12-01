package monitoring

import "testing"

func TestShouldSkipRouteExcludesHealthChecksOnly(t *testing.T) {
	for route, want := range map[string]bool{
		"/health":        true,
		"/health/ready":  true,
		"/metrics":       true,
		"/notifications": false,
	} {
		if got := shouldSkipRoute(route); got != want {
			t.Errorf("shouldSkipRoute(%q) = %v, want %v", route, got, want)
		}
	}
}
