package regulusadk

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestDecisionFromJSON(t *testing.T) {
	valid := []struct {
		body string
		want Decision
	}{
		{`{"decision":"allow","texts":["a"],"redactions":{"NINO":1}}`,
			Decision{Decision: "allow", Texts: []string{"a"}, Redactions: map[string]int{"NINO": 1}}},
		{`{"decision":"block","code":"missing_purpose","control":"regulus-policy","message":"blocked"}`,
			Decision{Decision: "block", Control: "regulus-policy", Code: "missing_purpose", Message: "blocked", Texts: []string{}, Redactions: map[string]int{}}},
	}
	for _, tc := range valid {
		d, err := DecisionFromJSON([]byte(tc.body))
		if err != nil {
			t.Fatalf("DecisionFromJSON(%s): %v", tc.body, err)
		}
		if d.Decision != tc.want.Decision || d.Code != tc.want.Code || d.Message != tc.want.Message ||
			len(d.Texts) != len(tc.want.Texts) || len(d.Redactions) != len(tc.want.Redactions) {
			t.Errorf("DecisionFromJSON(%s) = %#v, want %#v", tc.body, d, tc.want)
		}
	}
	invalid := []string{
		`[]`, `null`, `{}`, `{"decision":3}`, `{"decision":"maybe"}`,
		`{"decision":"allow","texts":[1,2]}`, `{"decision":"allow","redactions":{"NINO":"1"}}`,
		`{"decision":"allow","audit":[]}`, `{"decision":"allow","code":42}`,
	}
	for _, body := range invalid {
		if _, err := DecisionFromJSON([]byte(body)); err == nil {
			t.Errorf("DecisionFromJSON(%s) unexpectedly succeeded", body)
		}
	}
}

func TestDecisionHelpers(t *testing.T) {
	d := Decision{Decision: "block", Control: "regulus-policy", Code: "missing_purpose", Reason: "no purpose", Clause: "Art 6"}
	if d.Allowed() || d.Halts() || d.NeedsConfirmation() {
		t.Fatal("unexpected flags")
	}
	if !strings.Contains(d.RefusalMessage(), "missing_purpose") || !strings.Contains(d.RefusalMessage(), "no purpose") {
		t.Errorf("RefusalMessage = %q", d.RefusalMessage())
	}
	result := d.AsToolResult()
	if result["error"] != d.RefusalMessage() {
		t.Errorf("AsToolResult error = %v", result["error"])
	}
	detail, ok := result[ResultKey].(map[string]any)
	if !ok || detail["clause"] != "Art 6" || detail["code"] != "missing_purpose" {
		t.Errorf("AsToolResult detail = %#v", result[ResultKey])
	}
	u := DecisionUnreachable("HTTP 503", []string{"hello"})
	if u.Allowed() || u.Control != AdapterControl || u.Code != Unreachable || len(u.Texts) != 1 {
		t.Errorf("DecisionUnreachable = %#v", u)
	}
}

func TestCheckFailClosed(t *testing.T) {
	good := `{"decision":"allow","texts":["ok"],"redactions":{}}`
	cases := []struct {
		name   string
		server func(*httptest.Server)
		code   string
	}{
		{"server down", func(s *httptest.Server) { s.Close() }, Unreachable},
		{"non-200", func(s *httptest.Server) {
			s.Config.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				w.WriteHeader(503)
			})
		}, Unreachable},
		{"slow", func(s *httptest.Server) {
			s.Config.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				select {
				case <-r.Context().Done():
				case <-time.After(2 * time.Second):
				}
				_, _ = io.WriteString(w, good)
			})
		}, Unreachable},
		{"unreadable body", func(s *httptest.Server) {
			s.Config.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				_, _ = io.WriteString(w, "not json")
			})
		}, Unreachable},
		{"text count mismatch", func(s *httptest.Server) {
			s.Config.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				_, _ = io.WriteString(w, `{"decision":"allow","texts":[],"redactions":{}}`)
			})
		}, Unreachable},
		{"ok", func(s *httptest.Server) {
			s.Config.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				_, _ = io.WriteString(w, good)
			})
		}, ""},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				_, _ = io.WriteString(w, good)
			}))
			tc.server(s)
			defer s.Close()
			c, err := NewClient(WithBaseURL(s.URL), WithToken("tok"), WithTimeout(80*time.Millisecond))
			if err != nil {
				t.Fatal(err)
			}
			d := c.Check(context.Background(), "model", map[string]any{"purpose_code": "x"},
				CheckOptions{Texts: []string{"hello"}})
			if tc.code == "" {
				if !d.Allowed() || len(d.Texts) != 1 || d.Texts[0] != "ok" {
					t.Errorf("expected allow, got %#v", d)
				}
			} else if d.Allowed() || d.Code != tc.code || len(d.Texts) != 1 {
				t.Errorf("expected fail-closed block with texts aligned, got %#v", d)
			}
		})
	}
}

func TestCheckRequestAndAuth(t *testing.T) {
	var got map[string]any
	var auth string
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		auth = r.Header.Get("Authorization")
		body, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(body, &got)
		_, _ = io.WriteString(w, `{"decision":"allow","texts":["ok"],"redactions":{}}`)
	}))
	defer s.Close()
	c, err := NewClient(WithBaseURL(s.URL), WithToken("dev-token"))
	if err != nil {
		t.Fatal(err)
	}
	d := c.Check(context.Background(), "tool", map[string]any{"tenant_id": "acme"}, CheckOptions{
		Target: "get_balance", Confirmation: "confirmed", Args: map[string]any{"amount": 42},
	})
	if !d.Allowed() || auth != "Bearer dev-token" || got["phase"] != "tool" || got["target"] != "get_balance" || got["confirmation"] != "confirmed" {
		t.Errorf("unexpected check request: auth=%q body=%#v decision=%#v", auth, got, d)
	}
	args, ok := got["args"].(map[string]any)
	if !ok || args["amount"] != float64(42) {
		t.Errorf("args = %#v", got["args"])
	}
}

func TestRecordAndHealth(t *testing.T) {
	var events []map[string]any
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/v1/health":
			_, _ = io.WriteString(w, `{"version":"0.2.1","profile":"eu-ai-act"}`)
		case "/v1/audit/events":
			var ev map[string]any
			_ = json.NewDecoder(r.Body).Decode(&ev)
			events = append(events, ev)
			_, _ = io.WriteString(w, `{"sequence":1}`)
		default:
			w.WriteHeader(404)
		}
	}))
	defer s.Close()
	c, err := NewClient(WithBaseURL(s.URL))
	if err != nil {
		t.Fatal(err)
	}
	h, err := c.Health(context.Background())
	if err != nil || h["version"] != "0.2.1" {
		t.Errorf("Health = %#v, %v", h, err)
	}
	if err := c.Record(context.Background(), map[string]any{"tenant_id": "acme"}, AuditEvent{
		Type: "tool_execution", Operation: "tool.call", Resource: "get_balance",
		Details: map[string]any{"argument_names": []string{"account"}},
	}); err != nil {
		t.Fatal(err)
	}
	if len(events) != 1 || events[0]["operation"] != "tool.call" || events[0]["outcome"] != "success" {
		t.Errorf("events = %#v", events)
	}
	s.Close()
	if err := c.Record(context.Background(), nil, AuditEvent{Type: "error", Operation: "run.error"}); err == nil {
		t.Error("expected an error when the server is down")
	}
}

func TestClientValidationAndKillSwitch(t *testing.T) {
	t.Setenv("REGULUS_SERVER_TOKEN", "env-token")
	t.Setenv("REGULUS_SERVER_TIMEOUT", "2.5")
	c, err := NewClient()
	if err != nil || c.Token != "env-token" || c.Timeout != 2500000000 {
		t.Fatalf("NewClient env = %#v, %v", c, err)
	}
	for _, bad := range []string{"ftp://localhost", "http://", "http://localhost:0", "http://localhost:99999"} {
		t.Setenv("REGULUS_SERVER_URL", bad)
		if _, err := NewClient(); err == nil {
			t.Errorf("NewClient accepted bad URL %q", bad)
		}
	}
	t.Setenv("REGULUS_SERVER_URL", "")
	t.Setenv("REGULUS_SERVER_TIMEOUT", "nan")
	if _, err := NewClient(); err == nil {
		t.Error("NewClient accepted nan timeout")
	}
	t.Setenv("REGULUS_SERVER_TIMEOUT", "")

	var path, auth string
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		path, auth = r.URL.EscapedPath(), r.Header.Get("Authorization")
		_, _ = io.WriteString(w, `{"active":true,"pending_confirmation":false}`)
	}))
	defer s.Close()
	c, err = NewClient(WithBaseURL(s.URL), WithToken("dev-token"))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := c.ActivateKillSwitch(context.Background(), "tenant:acme", "ops-alice", "reason"); err != nil {
		t.Fatal(err)
	}
	if path != "/v1/kill-switch/tenant:acme/activate" || auth != "Bearer dev-token" {
		t.Errorf("kill switch path=%q auth=%q", path, auth)
	}
	for _, bad := range []string{"", "global ", "tenant:", "foo:bar", " app:bank"} {
		if err := ValidateKillSwitchScope(bad); err == nil {
			t.Errorf("ValidateKillSwitchScope accepted %q", bad)
		}
	}
	for _, good := range []string{"global", "app:bank", "tenant:acme", "agent:assistant", "app:a:b"} {
		if err := ValidateKillSwitchScope(good); err != nil {
			t.Errorf("ValidateKillSwitchScope rejected %q: %v", good, err)
		}
	}
}

func TestTokenNeverLogged(t *testing.T) {
	const secret = "super-secret-bearer-token"
	var logs bytes.Buffer
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(503)
		_, _ = io.WriteString(w, "unavailable")
	}))
	defer s.Close()
	c, err := NewClient(
		WithBaseURL(s.URL), WithToken(secret), WithTimeout(80*time.Millisecond),
		WithLogger(log.New(&logs, "", 0)),
	)
	if err != nil {
		t.Fatal(err)
	}
	d := c.Check(context.Background(), "model", nil, CheckOptions{Texts: []string{"hello"}})
	recordErr := c.Record(context.Background(), nil, AuditEvent{Type: "error", Operation: "run.error"})
	_, healthErr := c.Health(context.Background())
	s.Close()
	_, killErr := c.KillSwitch(context.Background(), "tenant:acme")
	for name, text := range map[string]string{
		"logger":         logs.String(),
		"decision":       d.Message + " " + d.Reason,
		"record error":   recordErr.Error(),
		"health error":   healthErr.Error(),
		"killSwitch err": killErr.Error(),
	} {
		if strings.Contains(text, secret) {
			t.Errorf("bearer token leaked into %s", name)
		}
	}
}
