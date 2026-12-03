package cowork

import (
	"context"
	"encoding/json"
	"net/http"
	"reflect"
	"regexp"
	"strings"
	"testing"

	"github.com/modelcontextprotocol/go-sdk/mcp"
)

func connect(t *testing.T, tools *Tools) *mcp.ClientSession {
	t.Helper()
	serverTransport, clientTransport := mcp.NewInMemoryTransports()
	ctx := context.Background()
	serverSession, err := tools.NewServer("test").Connect(ctx, serverTransport, nil)
	if err != nil {
		t.Fatal(err)
	}
	client, err := mcp.NewClient(&mcp.Implementation{Name: "test", Version: "1"}, nil).Connect(ctx, clientTransport, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = client.Close(); _ = serverSession.Wait() })
	return client
}

func call(t *testing.T, session *mcp.ClientSession, name string, args map[string]any) (map[string]any, bool) {
	t.Helper()
	res, err := session.CallTool(context.Background(), &mcp.CallToolParams{Name: name, Arguments: args})
	if err != nil {
		t.Fatal(err)
	}
	// Input validation errors are plain text, so data stays nil for them.
	var data map[string]any
	_ = json.Unmarshal([]byte(res.Content[0].(*mcp.TextContent).Text), &data)
	return data, res.IsError
}

func asJSON(t *testing.T, value any) string {
	t.Helper()
	text, err := json.Marshal(value)
	if err != nil {
		t.Fatal(err)
	}
	return string(text)
}

func TestTools_ReadToolsUseTheGatewayLookupAndReadContract(t *testing.T) {
	message := `{"_id":"0123456789abcdef01234567","channelId":2,"threadId":3,"authorId":7,"type":"TEXT","content":"context","createdAt":"2026-01-01T00:00:00Z"}`
	file := `{"_id":"0123456789abcdef01234566","channelId":2,"threadId":3,"authorId":7,"type":"FILE","content":"","createdAt":"2026-01-01T00:00:00Z","attachments":[{"name":"private"}]}`
	responses := map[string]string{
		"/api/team/teams":               `[{"id":1,"name":"Team"}]`,
		"/api/channel/teams/1/channels": `[{"id":2,"name":"backend","type":"TEXT"},{"id":99,"name":"direct","type":"DM"}]`,
		"/api/channel/channels/2/threads?page=0&includeArchived=false":                  `{"content":[{"id":3,"name":"Login"}],"number":0,"totalPages":2}`,
		"/api/chat/chat/channels/2/messages?threadId=3":                                 "[" + message + "," + file + "]",
		"/api/chat/chat/channels/2/messages?before=0123456789abcdef01234566&threadId=3": `[]`,
	}
	gateway := &fakeGateway{respond: func(_ int, r *http.Request, w http.ResponseWriter) {
		body, ok := responses[r.URL.RequestURI()]
		if !ok {
			w.WriteHeader(http.StatusNotFound)
			return
		}
		_, _ = w.Write([]byte(`{"data":` + body + `}`))
	}}
	tools, _ := newTestTools(t, gateway)
	session := connect(t, tools)

	listed, err := session.ListTools(context.Background(), nil)
	if err != nil {
		t.Fatal(err)
	}
	var names []string
	for _, tool := range listed.Tools {
		names = append(names, tool.Name)
	}
	if want := []string{"list_teams_and_channels", "list_threads", "post_thread_message", "read_thread"}; !reflect.DeepEqual(names, want) {
		t.Fatalf("tools = %v", names)
	}

	for _, tc := range []struct {
		name string
		args map[string]any
		want string
	}{
		{"list_teams_and_channels", map[string]any{}, `{"teams":[{"channels":[{"id":2,"name":"backend"}],"id":1,"name":"Team"}]}`},
		{"list_threads", map[string]any{"channelId": 2}, `{"channelId":2,"nextPage":1,"threads":[{"id":3,"name":"Login"}]}`},
		{"read_thread", map[string]any{"channelId": 2, "threadId": 3},
			`{"channelId":2,"messages":[{"_id":"0123456789abcdef01234567","authorId":7,"content":"context","createdAt":"2026-01-01T00:00:00Z"}],"nextBefore":"0123456789abcdef01234566","threadId":3}`},
		{"read_thread", map[string]any{"channelId": 2, "threadId": 3, "before": "0123456789abcdef01234566"},
			`{"channelId":2,"messages":[],"nextBefore":null,"threadId":3}`},
	} {
		data, isError := call(t, session, tc.name, tc.args)
		if got := asJSON(t, data); isError || got != tc.want {
			t.Fatalf("%s: isError=%v got %s", tc.name, isError, got)
		}
	}
	if len(gateway.requests) != len(responses) {
		t.Fatalf("requests = %d", len(gateway.requests))
	}
}

func TestTools_Forbidden_ReportsScopeWithoutUpstreamBody(t *testing.T) {
	tools, _ := newTestTools(t, http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusForbidden)
		_, _ = w.Write([]byte("sensitive upstream response"))
	}))
	session := connect(t, tools)
	for _, tc := range []struct {
		name  string
		args  map[string]any
		scope string
	}{
		{"list_teams_and_channels", map[string]any{}, "workspace:read"},
		{"list_threads", map[string]any{"channelId": 2}, "workspace:read"},
		{"read_thread", map[string]any{"channelId": 2, "threadId": 3}, "chat:read"},
		{"post_thread_message", map[string]any{"channelId": 2, "threadId": 3, "content": "report", "confirmed": true}, "chat:write"},
	} {
		data, isError := call(t, session, tc.name, tc.args)
		message, _ := data["error"].(string)
		if !isError || !strings.Contains(message, tc.scope) || strings.Contains(message, "sensitive") {
			t.Fatalf("%s: isError=%v error=%q", tc.name, isError, message)
		}
	}
}

func TestTools_Post_RequiresConfirmationAndKeepsOneClientMessageID(t *testing.T) {
	gateway := &fakeGateway{respond: func(n int, r *http.Request, w http.ResponseWriter) {
		if r.Method != http.MethodPost || r.URL.Path != messagesPath(2) {
			t.Errorf("unexpected %s %s", r.Method, r.URL.Path)
		}
		switch n {
		case 1:
			w.Header().Set("Retry-After", "1")
			w.WriteHeader(http.StatusTooManyRequests)
		case 2:
			w.WriteHeader(http.StatusServiceUnavailable)
		default:
			w.WriteHeader(http.StatusCreated)
			_, _ = w.Write([]byte(`{"data":{"queued":true}}`))
		}
	}}
	tools, _ := newTestTools(t, gateway)
	session := connect(t, tools)
	args := map[string]any{"channelId": 2, "threadId": 3, "content": "report", "confirmed": true}

	for _, invalid := range []map[string]any{
		{"channelId": 2, "threadId": 3, "content": "report", "confirmed": false},
		{"channelId": 2, "threadId": 3, "content": "report"},
		{"channelId": 2, "threadId": 3, "content": " \n ", "confirmed": true},
		{"channelId": 2, "threadId": 3, "content": "report", "confirmed": true, "clientMessageId": "not-a-uuid"},
	} {
		if _, isError := call(t, session, "post_thread_message", invalid); !isError {
			t.Fatalf("accepted %v", invalid)
		}
	}
	if len(gateway.requests) != 0 {
		t.Fatalf("invalid posts reached the gateway")
	}

	data, isError := call(t, session, "post_thread_message", args)
	id, _ := data["clientMessageId"].(string)
	if isError || data["status"] != "queued" || !regexp.MustCompile(uuidPattern).MatchString(id) {
		t.Fatalf("isError=%v data=%v", isError, data)
	}
	want := `{"clientMessageId":"` + id + `","content":"report","threadId":3,"type":"TEXT"}`
	for _, body := range gateway.bodies {
		if body != want {
			t.Fatalf("body %s, want %s", body, want)
		}
	}

	args["clientMessageId"] = id
	if data, isError = call(t, session, "post_thread_message", args); isError || data["clientMessageId"] != id || gateway.bodies[len(gateway.bodies)-1] != want {
		t.Fatalf("retry with clientMessageId: isError=%v data=%v", isError, data)
	}
}
