package regulusadk

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"iter"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	"google.golang.org/adk/v2/agent"
	"google.golang.org/adk/v2/agent/llmagent"
	"google.golang.org/adk/v2/model"
	"google.golang.org/adk/v2/plugin"
	"google.golang.org/adk/v2/runner"
	"google.golang.org/adk/v2/session"
	"google.golang.org/adk/v2/tool"
	"google.golang.org/adk/v2/tool/functiontool"
	"google.golang.org/genai"
)

type fakeControlPlane struct {
	mu             sync.Mutex
	checks         []map[string]any
	events         []map[string]any
	decide         func(phase string, body map[string]any) map[string]any
	status         int
	failPhase      string
	auditStatus    int
	auditOperation string
	raw            string
	slow           bool
	down           bool
}

func (f *fakeControlPlane) decideDefault(phase string, body map[string]any) map[string]any {
	resp := map[string]any{"decision": "allow", "texts": []string{}, "redactions": map[string]int{}}
	if texts, ok := body["texts"].([]any); ok {
		out := make([]string, 0, len(texts))
		for _, t := range texts {
			s, _ := t.(string)
			s = strings.ReplaceAll(s, "AB123456C", "<NINO_1>")
			s = strings.ReplaceAll(s, "jo@example.com", "<EMAIL_1>")
			out = append(out, s)
		}
		resp["texts"] = out
	}
	return resp
}

func (f *fakeControlPlane) handler(w http.ResponseWriter, r *http.Request) {
	body, _ := io.ReadAll(r.Body)
	var payload map[string]any
	_ = json.Unmarshal(body, &payload)
	f.mu.Lock()
	defer f.mu.Unlock()
	if r.URL.Path == "/v1/audit/events" {
		f.events = append(f.events, payload)
		op, _ := payload["operation"].(string)
		if f.auditStatus != 0 && f.auditStatus != 200 && (f.auditOperation == "" || f.auditOperation == op) {
			w.WriteHeader(f.auditStatus)
			return
		}
		_, _ = io.WriteString(w, `{"sequence":1}`)
		return
	}
	if r.URL.Path != "/v1/check" {
		w.WriteHeader(404)
		return
	}
	f.checks = append(f.checks, payload)
	phase, _ := payload["phase"].(string)
	if f.failPhase == "" || f.failPhase == phase {
		if f.down {
			if hijacker, ok := w.(http.Hijacker); ok {
				conn, _, _ := hijacker.Hijack()
				_ = conn.Close()
			}
			return
		}
		if f.slow {
			time.Sleep(3 * time.Second)
		}
		if f.status != 0 && f.status != 200 {
			w.WriteHeader(f.status)
			return
		}
		if f.raw != "" {
			_, _ = io.WriteString(w, f.raw)
			return
		}
	}
	var resp map[string]any
	if f.decide != nil {
		resp = f.decide(phase, payload)
	} else {
		resp = f.decideDefault(phase, payload)
	}
	if resp == nil {
		resp = f.decideDefault(phase, payload)
	}
	if _, ok := resp["texts"]; !ok {
		resp["texts"] = []string{}
	}
	if _, ok := resp["redactions"]; !ok {
		resp["redactions"] = map[string]int{}
	}
	_ = json.NewEncoder(w).Encode(resp)
}

func (f *fakeControlPlane) snapshotChecks() []map[string]any {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]map[string]any{}, f.checks...)
}

func (f *fakeControlPlane) snapshotEvents() []map[string]any {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]map[string]any{}, f.events...)
}

type stubModel struct {
	name         string
	calls        int
	lastUserText string
	respond      func(req *model.LLMRequest) *model.LLMResponse
}

func (m *stubModel) Name() string                     { return m.name }
func (m *stubModel) Capabilities() model.Capabilities { return model.Capabilities{} }
func (m *stubModel) GenerateContent(_ context.Context, req *model.LLMRequest, _ bool) iter.Seq2[*model.LLMResponse, error] {
	return func(yield func(*model.LLMResponse, error) bool) {
		m.calls++
		call := m.respond
		if call == nil {
			call = defaultResponse
		}
		yield(call(req), nil)
	}
}

func defaultResponse(req *model.LLMRequest) *model.LLMResponse {
	if len(req.Contents) > 0 {
		last := req.Contents[len(req.Contents)-1]
		for _, part := range last.Parts {
			if part.FunctionResponse != nil {
				balance := part.FunctionResponse.Response["balance"]
				return say("Your balance is " + scalar(balance) + ".")
			}
		}
	}
	return say("You said: " + userText(req))
}

func say(text string) *model.LLMResponse {
	return &model.LLMResponse{Content: &genai.Content{Role: "model", Parts: []*genai.Part{{Text: text}}}}
}

func userText(req *model.LLMRequest) string {
	var parts []string
	for _, part := range textParts(req.Contents) {
		parts = append(parts, part.Text)
	}
	return strings.Join(parts, " ")
}

type balanceArgs struct {
	Account string `json:"account,omitempty"`
}

type harness struct {
	runner    *runner.Runner
	sessions  session.Service
	model     *stubModel
	fake      *fakeControlPlane
	server    *httptest.Server
	toolCalls *int
}

func newHarness(t *testing.T, decide func(phase string, body map[string]any) map[string]any) *harness {
	t.Helper()
	fake := &fakeControlPlane{decide: decide}
	server := httptest.NewServer(http.HandlerFunc(fake.handler))
	t.Cleanup(server.Close)
	client, err := NewClient(WithBaseURL(server.URL), WithToken("test-token"), WithTimeout(2*time.Second))
	if err != nil {
		t.Fatal(err)
	}
	p, err := NewPlugin(client)
	if err != nil {
		t.Fatal(err)
	}
	calls := 0
	balTool, err := functiontool.New(functiontool.Config{
		Name: "get_balance", Description: "Returns the customer's account balance.",
	}, func(_ agent.Context, args balanceArgs) (map[string]any, error) {
		calls++
		return map[string]any{"balance": "1200 GBP", "note": "AB123456C", "region": "europe-west2"}, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	stub := &stubModel{name: "gemini-2.5-flash"}
	a, err := llmagent.New(llmagent.Config{
		Name: "assistant", Model: stub, Tools: []tool.Tool{balTool},
	})
	if err != nil {
		t.Fatal(err)
	}
	sessions := session.InMemoryService()
	r, err := runner.New(runner.Config{
		AppName: "bank", Agent: a, SessionService: sessions,
		PluginConfig: runner.PluginConfig{Plugins: []*plugin.Plugin{p}},
	})
	if err != nil {
		t.Fatal(err)
	}
	return &harness{runner: r, sessions: sessions, model: stub, fake: fake, server: server, toolCalls: &calls}
}

func (h *harness) turn(t *testing.T, message string, state map[string]any) (string, []*session.Event) {
	t.Helper()
	ctx := context.Background()
	created, err := h.sessions.Create(ctx, &session.CreateRequest{
		AppName: "bank", UserID: "customer-1", State: state,
	})
	if err != nil {
		t.Fatal(err)
	}
	var reply []string
	var events []*session.Event
	for ev, err := range h.runner.Run(ctx, "customer-1", created.Session.ID(),
		genai.NewContentFromText(message, genai.RoleUser), agent.RunConfig{}) {
		if err != nil {
			t.Fatalf("runner error: %v", err)
		}
		events = append(events, ev)
		if ev.Content != nil && ev.Author != "user" {
			for _, part := range textParts([]*genai.Content{ev.Content}) {
				reply = append(reply, part.Text)
			}
		}
	}
	return strings.Join(reply, "\n"), events
}

func goodState() map[string]any {
	return map[string]any{
		PurposeCode: "account-servicing", Region: "europe-west2", TenantID: "acme",
	}
}

func TestReplaceLeavesPreservesSortedKeyOrder(t *testing.T) {
	value := map[string]any{"balance": "1200 GBP", "note": "AB123456C", "region": "europe-west2"}
	want := map[string]any{"balance": "<BALANCE>", "note": "<NINO_1>", "region": "<REGION>"}
	for i := 0; i < 200; i++ {
		got := replaceLeaves(value, []string{"<BALANCE>", "<NINO_1>", "<REGION>"})
		if !reflect.DeepEqual(got, want) {
			t.Fatalf("replaceLeaves iteration %d = %#v, want %#v", i, got, want)
		}
	}
}

func TestRedactionBeforeModelAndToolResult(t *testing.T) {
	h := newHarness(t, nil)
	var lastToolNote string
	h.model.respond = func(req *model.LLMRequest) *model.LLMResponse {
		h.model.lastUserText = userText(req)
		for _, content := range req.Contents {
			for _, part := range content.Parts {
				if part.FunctionResponse != nil {
					lastToolNote, _ = part.FunctionResponse.Response["note"].(string)
					return say("Your balance is " + scalar(part.FunctionResponse.Response["balance"]) + ".")
				}
			}
		}
		return &model.LLMResponse{Content: &genai.Content{Role: "model", Parts: []*genai.Part{
			{FunctionCall: &genai.FunctionCall{Name: "get_balance", Args: map[string]any{"account": "1234"}}},
		}}}
	}
	reply, _ := h.turn(t, "My NINO is AB123456C, my email is jo@example.com. What is my balance?", goodState())
	if strings.Contains(h.model.lastUserText, "AB123456C") || strings.Contains(h.model.lastUserText, "jo@example.com") {
		t.Errorf("PII reached the model: %q", h.model.lastUserText)
	}
	if !strings.Contains(h.model.lastUserText, "<NINO_1>") || !strings.Contains(h.model.lastUserText, "<EMAIL_1>") {
		t.Errorf("redaction tokens missing: %q", h.model.lastUserText)
	}
	if lastToolNote != "<NINO_1>" {
		t.Errorf("tool result string leaf was not redacted: %q", lastToolNote)
	}
	if !strings.Contains(reply, "1200 GBP") {
		t.Errorf("tool did not run: %q", reply)
	}
	checks := h.fake.snapshotChecks()
	var modelCheck bool
	for _, c := range checks {
		if c["phase"] == "model" {
			texts, _ := c["texts"].([]any)
			if len(texts) > 1 {
				modelCheck = true
			}
		}
	}
	if !modelCheck {
		t.Errorf("expected a model check carrying text parts plus function-response leaves: %#v", checks)
	}
	var audited bool
	for _, e := range h.fake.snapshotEvents() {
		if e["operation"] == "model.call" {
			audited = true
		}
	}
	if !audited {
		t.Errorf("model.call was not audited: %#v", h.fake.snapshotEvents())
	}
}

func TestBlockedModelNeverReachesModel(t *testing.T) {
	h := newHarness(t, func(phase string, body map[string]any) map[string]any {
		if phase == "model" {
			return map[string]any{"decision": "block", "control": "regulus-policy", "code": "missing_purpose",
				"message": "Regulus blocked this call: missing_purpose"}
		}
		return nil
	})
	reply, _ := h.turn(t, "Hello", goodState())
	if h.model.calls != 0 {
		t.Errorf("model was called %d times", h.model.calls)
	}
	if !strings.Contains(reply, "missing_purpose") {
		t.Errorf("refusal text missing: %q", reply)
	}
}

func TestBlockedToolNeverRuns(t *testing.T) {
	h := newHarness(t, nil)
	// A stub that emits a function call on the first model turn.
	h.model.respond = func(req *model.LLMRequest) *model.LLMResponse {
		for _, content := range req.Contents {
			for _, part := range content.Parts {
				if part.FunctionResponse != nil {
					return say("tool returned")
				}
			}
		}
		return &model.LLMResponse{Content: &genai.Content{Role: "model", Parts: []*genai.Part{
			{Text: "calling tool"},
			{FunctionCall: &genai.FunctionCall{Name: "get_balance", Args: map[string]any{"account": "1234"}}},
		}}}
	}
	decide := func(phase string, body map[string]any) map[string]any {
		if phase == "tool" {
			return map[string]any{"decision": "block", "control": "regulus-policy", "code": "tool_blocked",
				"message": "Regulus blocked this tool call: tool_blocked"}
		}
		return nil
	}
	h.fake.mu.Lock()
	h.fake.decide = decide
	h.fake.mu.Unlock()
	_, events := h.turn(t, "What is my balance?", goodState())
	if *h.toolCalls != 0 {
		t.Errorf("tool ran %d times", *h.toolCalls)
	}
	var refusal string
	for _, ev := range events {
		if ev.Content == nil {
			continue
		}
		for _, part := range functionResponseParts([]*genai.Content{ev.Content}) {
			if msg, ok := part.FunctionResponse.Response["error"].(string); ok {
				refusal = msg
			}
		}
	}
	if !strings.Contains(refusal, "tool_blocked") {
		t.Errorf("tool refusal missing from function response: %q", refusal)
	}
	var toolCheck bool
	for _, c := range h.fake.snapshotChecks() {
		if c["phase"] == "tool" {
			toolCheck = true
			args, _ := c["args"].(map[string]any)
			if args["account"] != "1234" {
				t.Errorf("tool args not sent to /v1/check: %#v", c)
			}
		}
	}
	if !toolCheck {
		t.Error("no tool phase check")
	}
	for _, e := range h.fake.snapshotEvents() {
		if e["operation"] == "tool.call" {
			t.Error("a blocked tool call was audited as tool.call")
		}
	}
}

func TestToolConfirmationAndArgsAudit(t *testing.T) {
	h := newHarness(t, nil)
	h.model.respond = func(req *model.LLMRequest) *model.LLMResponse {
		for _, content := range req.Contents {
			for _, part := range content.Parts {
				if part.FunctionResponse != nil {
					return say("balance: " + scalar(part.FunctionResponse.Response["balance"]))
				}
			}
		}
		return &model.LLMResponse{Content: &genai.Content{Role: "model", Parts: []*genai.Part{
			{FunctionCall: &genai.FunctionCall{Name: "get_balance", Args: map[string]any{"account": "secret-123"}}},
		}}}
	}
	var seenConfirmation bool
	h.fake.mu.Lock()
	h.fake.decide = func(phase string, body map[string]any) map[string]any {
		if phase == "tool" {
			if body["confirmation"] == "confirmed" {
				return nil
			}
			seenConfirmation = true
			return map[string]any{"decision": "require_confirmation", "control": "regulus-policy",
				"code": "confirmation_required", "message": "Please confirm this tool call"}
		}
		return nil
	}
	h.fake.mu.Unlock()
	_, events := h.turn(t, "What is my balance?", goodState())
	if !seenConfirmation || *h.toolCalls != 0 {
		t.Errorf("confirmation flow failed: seen=%v toolCalls=%d", seenConfirmation, *h.toolCalls)
	}
	var asked bool
	for _, ev := range events {
		if len(ev.Actions.RequestedToolConfirmations) > 0 {
			asked = true
		}
	}
	if !asked {
		t.Error("no tool confirmation was requested through ADK")
	}
	// Once a human confirms, allow the tool and assert the argument names are
	// audited without leaking argument values.
	h.fake.mu.Lock()
	h.fake.decide = nil
	h.fake.mu.Unlock()
	_, _ = h.turn(t, "What is my balance?", goodState())
	var auditedArgs map[string]any
	for _, e := range h.fake.snapshotEvents() {
		if e["operation"] == "tool.call" {
			details, _ := e["details"].(map[string]any)
			auditedArgs = details
		}
	}
	if auditedArgs == nil {
		t.Fatal("tool.call was not audited")
	}
	names, _ := auditedArgs["argument_names"].([]any)
	if len(names) != 1 || names[0] != "account" {
		t.Errorf("audited argument_names = %#v, want [account]", names)
	}
	raw, _ := json.Marshal(auditedArgs)
	if strings.Contains(string(raw), "secret-123") {
		t.Errorf("tool argument value leaked into audit event: %s", raw)
	}
}

func TestHaltEndsInvocation(t *testing.T) {
	h := newHarness(t, func(phase string, body map[string]any) map[string]any {
		if phase == "run" {
			return map[string]any{"decision": "halt", "control": "regulus-kill-switch",
				"code": "kill_switch_active", "message": "Regulus halted this run: kill_switch_active"}
		}
		return nil
	})
	reply, _ := h.turn(t, "Hello", goodState())
	if h.model.calls != 0 {
		t.Errorf("model was called %d times after halt", h.model.calls)
	}
	if !strings.Contains(reply, "kill_switch_active") {
		t.Errorf("halt message missing: %q", reply)
	}
}

func TestResidencyContextPropagated(t *testing.T) {
	h := newHarness(t, func(phase string, body map[string]any) map[string]any {
		if phase == "model" {
			ctx, _ := body["context"].(map[string]any)
			if ctx["region"] != "us-central1" {
				return map[string]any{"decision": "block", "code": "missing_region", "message": "region not sent"}
			}
			return map[string]any{"decision": "block", "control": "regulus-data-residency",
				"code": "residency_violation", "message": "Regulus refused: residency_violation"}
		}
		return nil
	})
	state := goodState()
	state[Region] = "us-central1"
	reply, _ := h.turn(t, "Hello", state)
	if !strings.Contains(reply, "residency_violation") || h.model.calls != 0 {
		t.Errorf("residency refusal failed: reply=%q modelCalls=%d", reply, h.model.calls)
	}
}

func TestAuditFailureAfterToolEndsInvocation(t *testing.T) {
	h := newHarness(t, nil)
	h.model.respond = func(req *model.LLMRequest) *model.LLMResponse {
		for _, content := range req.Contents {
			for _, part := range content.Parts {
				if part.FunctionResponse != nil {
					return say("tool result received")
				}
			}
		}
		return &model.LLMResponse{Content: &genai.Content{Role: "model", Parts: []*genai.Part{{
			FunctionCall: &genai.FunctionCall{Name: "get_balance", Args: map[string]any{"account": "1234"}},
		}}}}
	}
	h.fake.mu.Lock()
	h.fake.auditStatus = 503
	h.fake.auditOperation = "tool.call"
	h.fake.mu.Unlock()
	_, events := h.turn(t, "Call the balance tool", goodState())
	if *h.toolCalls != 1 {
		t.Fatalf("tool calls = %d, want 1", *h.toolCalls)
	}
	var refusal string
	for _, ev := range events {
		if ev.Content == nil {
			continue
		}
		for _, part := range functionResponseParts([]*genai.Content{ev.Content}) {
			if msg, ok := part.FunctionResponse.Response["error"].(string); ok {
				refusal = msg
			}
		}
	}
	if !strings.Contains(refusal, "Audit recording failed; invocation ended") {
		t.Errorf("fixed audit refusal missing: %q", refusal)
	}
	if strings.Contains(refusal, h.server.URL) || strings.Contains(refusal, "HTTP 503") {
		t.Errorf("raw audit error leaked into tool response: %q", refusal)
	}
}

func TestFailClosedForModelToolAndOutputPhases(t *testing.T) {
	for _, phase := range []string{"model", "tool", "model_output"} {
		for _, failure := range []string{"down", "slow", "non-200", "bad-body"} {
			t.Run(phase+"/"+failure, func(t *testing.T) {
				h := newHarness(t, nil)
				if phase == "tool" {
					h.model.respond = func(req *model.LLMRequest) *model.LLMResponse {
						for _, content := range req.Contents {
							for _, part := range content.Parts {
								if part.FunctionResponse != nil {
									return say("tool result")
								}
							}
						}
						return &model.LLMResponse{Content: &genai.Content{Role: "model", Parts: []*genai.Part{{
							FunctionCall: &genai.FunctionCall{Name: "get_balance", Args: map[string]any{"account": "1234"}},
						}}}}
					}
				}
				h.fake.mu.Lock()
				h.fake.failPhase = phase
				switch failure {
				case "down":
					h.fake.down = true
				case "slow":
					h.fake.slow = true
				case "non-200":
					h.fake.status = 503
				case "bad-body":
					h.fake.raw = "not json"
				}
				h.fake.mu.Unlock()
				reply, events := h.turn(t, "Hello", goodState())
				var eventText []string
				for _, ev := range events {
					if ev.Content != nil {
						eventText = append(eventText, userText(&model.LLMRequest{Contents: []*genai.Content{ev.Content}}))
					}
				}
				observed := reply + " " + strings.Join(eventText, " ") + " " + fmt.Sprint(h.fake.snapshotChecks())
				if phase == "tool" && *h.toolCalls != 0 {
					t.Errorf("phase=%s failure=%s allowed tool execution: %d", phase, failure, *h.toolCalls)
				}
				if phase == "model" && h.model.calls != 0 {
					t.Errorf("phase=%s failure=%s allowed model call: %d", phase, failure, h.model.calls)
				}
				if !strings.Contains(observed, Unreachable) {
					t.Errorf("phase=%s failure=%s did not fail closed: %q", phase, failure, observed)
				}
			})
		}
	}
}

func TestFailClosedWhenServerUnavailable(t *testing.T) {
	for _, tc := range []struct {
		name   string
		status int
		raw    string
		slow   bool
		close  bool
	}{
		{"server down", 0, "", false, true},
		{"slow", 0, "", true, false},
		{"non-200", 503, "", false, false},
		{"unexpected body", 0, "not json", false, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			h := newHarness(t, nil)
			if tc.close {
				h.server.Close()
			} else {
				h.fake.mu.Lock()
				h.fake.status, h.fake.raw, h.fake.slow = tc.status, tc.raw, tc.slow
				h.fake.mu.Unlock()
			}
			reply, _ := h.turn(t, "Hello", goodState())
			if h.model.calls != 0 {
				t.Errorf("model was called %d times while failing closed", h.model.calls)
			}
			if !strings.Contains(reply, Unreachable) {
				t.Errorf("fail-closed refusal missing: %q", reply)
			}
		})
	}
}

func TestRedactedTextCountMismatchBlocksModelCall(t *testing.T) {
	h := newHarness(t, func(phase string, body map[string]any) map[string]any {
		if phase == "model" {
			return map[string]any{"decision": "allow", "texts": []string{}, "redactions": map[string]int{}}
		}
		return nil
	})
	reply, _ := h.turn(t, "Hello", goodState())
	if h.model.calls != 0 {
		t.Errorf("model was called %d times on a text-count mismatch", h.model.calls)
	}
	if !strings.Contains(reply, "redacted text count mismatch") {
		t.Errorf("count-mismatch refusal missing: %q", reply)
	}
}
