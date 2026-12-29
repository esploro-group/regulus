// An ADK Go agent governed by Regulus, offline: a stub model, no API keys.
//
// Start the control plane first (from the repository root):
//
//	./gradlew :platform:server:regulus-server:shadowJar
//	REGULUS_SERVER_TOKEN=dev-token java -jar platform/server/regulus-server/build/libs/regulus-server-*.jar \
//	    serve --profiles eu-ai-act,uk-gdpr,fca-sysc --deployment-region europe-west2 \
//	    --audit-file build/regulus-go-audit.jsonl
//
// Then:
//
//	REGULUS_SERVER_TOKEN=dev-token go run ./examples/quickstart
//
// It runs five turns and exits non-zero if any control did not behave as expected.
package main

import (
	"context"
	"fmt"
	"iter"
	"os"
	"strings"

	"google.golang.org/adk/v2/agent"
	"google.golang.org/adk/v2/agent/llmagent"
	"google.golang.org/adk/v2/model"
	"google.golang.org/adk/v2/plugin"
	"google.golang.org/adk/v2/runner"
	"google.golang.org/adk/v2/session"
	"google.golang.org/adk/v2/tool"
	"google.golang.org/adk/v2/tool/functiontool"
	"google.golang.org/genai"

	regulusadk "github.com/esploro-group/regulus/adapters/go"
)

const appName, userID, tenant = "bank", "customer-1", "acme"

type stubModel struct {
	name         string
	lastUserText string
}

func (m *stubModel) Name() string                     { return m.name }
func (m *stubModel) Capabilities() model.Capabilities { return model.Capabilities{} }
func (m *stubModel) GenerateContent(_ context.Context, req *model.LLMRequest, _ bool) iter.Seq2[*model.LLMResponse, error] {
	return func(yield func(*model.LLMResponse, error) bool) {
		var userParts []string
		for _, content := range req.Contents {
			for _, part := range content.Parts {
				if part.FunctionResponse != nil {
					balance, _ := part.FunctionResponse.Response["balance"].(string)
					yield(say("Your balance is "+balance+"."), nil)
					return
				}
				if part.Text != "" && !part.Thought {
					userParts = append(userParts, part.Text)
				}
			}
		}
		m.lastUserText = strings.Join(userParts, " ")
		if strings.Contains(strings.ToLower(m.lastUserText), "balance") {
			yield(&model.LLMResponse{Content: &genai.Content{Role: "model", Parts: []*genai.Part{
				{FunctionCall: &genai.FunctionCall{Name: "get_balance", Args: map[string]any{}}},
			}}}, nil)
			return
		}
		yield(say("You said: "+m.lastUserText), nil)
	}
}

func say(text string) *model.LLMResponse {
	return &model.LLMResponse{Content: &genai.Content{Role: "model", Parts: []*genai.Part{{Text: text}}}}
}

type balanceArgs struct{}

func getBalance(_ agent.Context, _ balanceArgs) (map[string]any, error) {
	return map[string]any{"balance": "1200 GBP"}, nil
}

func goodState() map[string]any {
	return map[string]any{
		regulusadk.PurposeCode: "account-servicing",
		regulusadk.Region:      "europe-west2",
		regulusadk.TenantID:    tenant,
	}
}

func turn(ctx context.Context, r *runner.Runner, sessions session.Service,
	title, message string, state map[string]any,
) (string, error) {
	created, err := sessions.Create(ctx, &session.CreateRequest{
		AppName: appName, UserID: userID, State: state,
	})
	if err != nil {
		return "", err
	}
	var reply []string
	for ev, err := range r.Run(ctx, userID, created.Session.ID(),
		genai.NewContentFromText(message, genai.RoleUser), agent.RunConfig{}) {
		if err != nil {
			return "", err
		}
		if ev.Content != nil && ev.Author != "user" {
			for _, part := range ev.Content.Parts {
				if part.Text != "" {
					reply = append(reply, part.Text)
				}
			}
		}
	}
	text := strings.Join(reply, "\n")
	fmt.Printf("\n== %s\nuser:  %s\nagent: %s\n", title, message, text)
	return text, nil
}

func main() {
	os.Exit(run())
}

func run() int {
	ctx := context.Background()
	client, err := regulusadk.NewClient()
	if err != nil {
		fmt.Printf("Invalid client configuration: %v\n", err)
		return 2
	}
	health, err := client.Health(ctx)
	if err != nil {
		fmt.Printf("Cannot reach the Regulus control plane at %s (%v). Start it first; see the top of this file.\n", client.BaseURL, err)
		return 2
	}
	fmt.Printf("Regulus control plane %v at %s, profile %v\n", health["version"], client.BaseURL, health["profile"])
	if controls, ok := health["controls"].([]any); ok {
		var names []string
		for _, c := range controls {
			names = append(names, fmt.Sprint(c))
		}
		fmt.Println("Controls, in order: " + strings.Join(names, ", "))
	}
	p, err := regulusadk.NewPlugin(client)
	if err != nil {
		fmt.Println(err)
		return 2
	}
	balTool, err := functiontool.New(functiontool.Config{
		Name: "get_balance", Description: "Returns the customer's account balance.",
	}, getBalance)
	if err != nil {
		fmt.Println(err)
		return 2
	}
	stub := &stubModel{name: "gemini-2.5-flash"}
	a, err := llmagent.New(llmagent.Config{
		Name: "assistant", Model: stub, Instruction: "You are a bank assistant.", Tools: []tool.Tool{balTool},
	})
	if err != nil {
		fmt.Println(err)
		return 2
	}
	sessions := session.InMemoryService()
	r, err := runner.New(runner.Config{
		AppName: appName, Agent: a, SessionService: sessions,
		PluginConfig: runner.PluginConfig{Plugins: []*plugin.Plugin{p}},
	})
	if err != nil {
		fmt.Println(err)
		return 2
	}

	var failures []string
	expect := func(ok bool, what string) {
		if ok {
			fmt.Println("  ok:   " + what)
		} else {
			fmt.Println("  FAIL: " + what)
			failures = append(failures, what)
		}
	}

	reply, err := turn(ctx, r, sessions, "1. PII is redacted before the model sees it",
		"My NINO is AB123456C and my email is jo@example.com. What is my balance?", goodState())
	if err != nil {
		fmt.Println(err)
		return 1
	}
	fmt.Printf("model saw: %s\n", stub.lastUserText)
	expect(!strings.Contains(stub.lastUserText, "AB123456C") && strings.Contains(stub.lastUserText, "<NINO_1>"), "NINO redacted")
	expect(strings.Contains(stub.lastUserText, "<EMAIL_1>"), "email redacted")
	expect(strings.Contains(reply, "1200 GBP"), "the balance tool ran")

	noPurpose := map[string]any{}
	for k, v := range goodState() {
		if k != regulusadk.PurposeCode {
			noPurpose[k] = v
		}
	}
	reply, err = turn(ctx, r, sessions, "2. No purpose code: blocked under UK GDPR", "What is my balance?", noPurpose)
	if err != nil {
		fmt.Println(err)
		return 1
	}
	expect(strings.Contains(reply, "missing_purpose"), "missing_purpose refusal")

	outside := map[string]any{}
	for k, v := range goodState() {
		outside[k] = v
	}
	outside[regulusadk.Region] = "us-central1"
	reply, err = turn(ctx, r, sessions, "3. Processing outside the residency allowlist", "Hello", outside)
	if err != nil {
		fmt.Println(err)
		return 1
	}
	expect(strings.Contains(reply, "residency_violation"), "residency_violation refusal")

	scope := "tenant:" + tenant
	if _, err := client.ActivateKillSwitch(ctx, scope, "ops-alice", "suspected prompt injection"); err != nil {
		fmt.Printf("\nCould not activate the kill switch (%v). Start the server with REGULUS_SERVER_TOKEN set and export the same token here.\n", err)
		return 2
	}
	reply, err = turn(ctx, r, sessions, "4. Kill switch on "+scope, "What is my balance?", goodState())
	if err != nil {
		fmt.Println(err)
		return 1
	}
	expect(strings.Contains(reply, "kill_switch_active"), "kill switch stops the run")
	pending, err := client.RequestKillSwitchDeactivation(ctx, scope, "ops-alice", "resolved")
	if err != nil {
		fmt.Println(err)
		return 1
	}
	expect(pending["active"] == true && pending["pending_confirmation"] == true, "lifting it needs a second operator")
	lifted, err := client.ConfirmKillSwitchDeactivation(ctx, scope, "ops-bob")
	if err != nil {
		fmt.Println(err)
		return 1
	}
	expect(lifted["active"] == false, "a second operator lifted it")

	reply, err = turn(ctx, r, sessions, "5. Back to normal", "Hello", goodState())
	if err != nil {
		fmt.Println(err)
		return 1
	}
	expect(reply == "You said: Hello", "normal reply")

	fmt.Println("\nEvery decision above is on the server's hash-chained audit trail; check it with: regulus audit verify <audit file>")
	if len(failures) > 0 {
		fmt.Printf("\n%d check(s) failed\n", len(failures))
		return 1
	}
	fmt.Println("\nAll checks passed.")
	return 0
}
