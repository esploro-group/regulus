package regulusadk

import (
	"context"
	"os"
	"strings"
	"testing"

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

// TestAgainstRealServer exercises the client and plugin against a real
// regulus-server when REGULUS_SERVER_URL is set (as in CI).
func TestAgainstRealServer(t *testing.T) {
	baseURL := os.Getenv("REGULUS_SERVER_URL")
	if baseURL == "" {
		t.Skip("set REGULUS_SERVER_URL to run against a real regulus-server")
	}
	ctx := context.Background()
	client, err := NewClient(WithBaseURL(baseURL))
	if err != nil {
		t.Fatal(err)
	}
	health, err := client.Health(ctx)
	if err != nil {
		t.Fatalf("health: %v", err)
	}
	if health["version"] == nil {
		t.Errorf("health missing version: %#v", health)
	}
	p, err := NewPlugin(client)
	if err != nil {
		t.Fatal(err)
	}
	balTool, err := functiontool.New(functiontool.Config{
		Name: "get_balance", Description: "Returns the customer's account balance.",
	}, func(_ agent.Context, _ balanceArgs) (map[string]any, error) {
		return map[string]any{"balance": "1200 GBP"}, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	stub := &stubModel{name: "gemini-2.5-flash"}
	a, err := llmagent.New(llmagent.Config{Name: "assistant", Model: stub, Tools: []tool.Tool{balTool}})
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
	created, err := sessions.Create(ctx, &session.CreateRequest{
		AppName: "bank", UserID: "customer-1", State: goodState(),
	})
	if err != nil {
		t.Fatal(err)
	}
	stub.respond = func(req *model.LLMRequest) *model.LLMResponse {
		if text := userText(req); text != "" {
			stub.lastUserText = text
		}
		for _, content := range req.Contents {
			for _, part := range content.Parts {
				if part.FunctionResponse != nil {
					return say("Your balance is " + scalar(part.FunctionResponse.Response["balance"]) + ".")
				}
			}
		}
		return say("You said: " + userText(req))
	}
	var reply []string
	for ev, err := range r.Run(ctx, "customer-1", created.Session.ID(),
		genai.NewContentFromText("My NINO is AB123456C. Hello.", genai.RoleUser), agent.RunConfig{}) {
		if err != nil {
			t.Fatalf("run: %v", err)
		}
		if ev.Content != nil {
			for _, part := range textParts([]*genai.Content{ev.Content}) {
				reply = append(reply, part.Text)
			}
		}
	}
	text := strings.Join(reply, " ")
	if strings.Contains(text, Unreachable) {
		t.Errorf("fail-closed block on a live server: %q", text)
	}
	if strings.Contains(stub.lastUserText, "AB123456C") || stub.lastUserText == "" {
		t.Errorf("PII was not redacted before the model: %q", stub.lastUserText)
	}
}
