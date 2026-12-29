package regulusadk

import (
	"errors"
	"fmt"
	"iter"
	"sort"
	"strings"

	"google.golang.org/adk/v2/agent"
	"google.golang.org/adk/v2/agent/llmagent"
	"google.golang.org/adk/v2/model"
	"google.golang.org/adk/v2/plugin"
	"google.golang.org/adk/v2/tool"
	"google.golang.org/genai"
)

// Plugin enforces the Regulus controls through ADK's lifecycle callbacks.
// Register it first in runner.PluginConfig.Plugins so blocked calls never
// reach other plugins.
type Plugin struct {
	client *Client
}

// NewPlugin builds an ADK Go plugin backed by the given control-plane client.
func NewPlugin(client *Client) (*plugin.Plugin, error) {
	if client == nil {
		return nil, errors.New("regulusadk: a client is required")
	}
	p := &Plugin{client: client}
	return plugin.New(plugin.Config{
		Name:                 "regulus",
		BeforeRunCallback:    p.beforeRun,
		BeforeAgentCallback:  p.beforeAgent,
		BeforeModelCallback:  p.beforeModel,
		AfterModelCallback:   p.afterModel,
		OnModelErrorCallback: p.onModelError,
		BeforeToolCallback:   p.beforeTool,
		AfterToolCallback:    p.afterTool,
		OnToolErrorCallback:  p.onToolError,
		OnAgentErrorCallback: p.onAgentError,
	})
}

func (p *Plugin) beforeRun(ctx agent.InvocationContext) (*genai.Content, error) {
	callCtx, appName := invocationInfo(ctx)
	d := p.client.Check(ctx, "run", callCtx, CheckOptions{Target: appName})
	if d.Allowed() {
		return nil, nil
	}
	if d.Halts() {
		ctx.EndInvocation()
	}
	return refusalContent(d), nil
}

func (p *Plugin) beforeAgent(ctx agent.Context) (*genai.Content, error) {
	callCtx := callbackContext(ctx)
	name := ctx.AgentName()
	if err := p.client.Record(ctx, callCtx, AuditEvent{
		Type: "agent_invocation", Operation: "agent.start", Resource: name,
	}); err != nil {
		return nil, err
	}
	d := p.client.Check(ctx, "agent", callCtx, CheckOptions{Target: name})
	if d.Allowed() {
		return nil, nil
	}
	if d.Halts() {
		ctx.EndInvocation()
	}
	return refusalContent(d), nil
}

func (p *Plugin) beforeModel(ctx agent.Context, req *model.LLMRequest) (*model.LLMResponse, error) {
	parts := textParts(req.Contents)
	toolParts := functionResponseParts(req.Contents)
	leaves := make([][]string, 0, len(toolParts))
	for _, part := range toolParts {
		leaves = append(leaves, stringLeaves(part.FunctionResponse.Response))
	}
	texts := make([]string, 0, len(parts))
	for _, part := range parts {
		texts = append(texts, part.Text)
	}
	for _, values := range leaves {
		texts = append(texts, values...)
	}
	callCtx := callbackContext(ctx)
	d := p.client.Check(ctx, "model", callCtx, CheckOptions{
		Target: modelID(ctx, req), Texts: texts,
	})
	if !d.Allowed() {
		if d.Halts() {
			ctx.EndInvocation()
		}
		return refusalResponse(d), nil
	}
	if len(d.Texts) != len(texts) {
		return refusalResponse(DecisionUnreachable("redacted text count mismatch", texts)), nil
	}
	for i, part := range parts {
		part.Text = d.Texts[i]
	}
	offset := len(parts)
	for i, part := range toolParts {
		count := len(leaves[i])
		replacement := replaceLeaves(part.FunctionResponse.Response, d.Texts[offset:offset+count])
		offset += count
		if equalStringSlices(stringLeaves(replacement), leaves[i]) {
			continue
		}
		// Replace, never mutate: the tool's own result stays in the session.
		fr := *part.FunctionResponse
		fr.Response = replacement
		cp := *part
		cp.FunctionResponse = &fr
		*part = cp
	}
	return nil, nil
}

func (p *Plugin) afterModel(ctx agent.Context, resp *model.LLMResponse, _ error) (*model.LLMResponse, error) {
	if isRefusalResponse(resp) {
		return nil, nil // the refusing control already recorded its decision
	}
	callCtx := callbackContext(ctx)
	modelName := resp.ModelVersion
	details := map[string]any{}
	if modelName != "" {
		details["model"] = modelName
	}
	if resp.FinishReason != "" {
		details["finish_reason"] = string(resp.FinishReason)
	}
	if resp.ErrorCode != "" {
		details["error_code"] = resp.ErrorCode
	}
	if resp.Partial {
		details["partial"] = true
	}
	if resp.UsageMetadata != nil {
		if resp.UsageMetadata.PromptTokenCount != 0 {
			details["input_tokens"] = resp.UsageMetadata.PromptTokenCount
		}
		if resp.UsageMetadata.CandidatesTokenCount != 0 {
			details["output_tokens"] = resp.UsageMetadata.CandidatesTokenCount
		}
	}
	outcome := "success"
	if resp.ErrorCode != "" {
		outcome = "failure"
	}
	if err := p.client.Record(ctx, callCtx, AuditEvent{
		Type: "llm_call", Operation: "model.call", Resource: modelName,
		Outcome: outcome, Message: resp.ErrorMessage, Details: details,
	}); err != nil {
		return nil, err
	}
	if resp.Content == nil {
		return nil, nil
	}
	parts := textParts([]*genai.Content{resp.Content})
	if len(parts) == 0 {
		return nil, nil
	}
	texts := make([]string, 0, len(parts))
	for _, part := range parts {
		texts = append(texts, part.Text)
	}
	d := p.client.Check(ctx, "model_output", callCtx, CheckOptions{Target: modelName, Texts: texts})
	if !d.Allowed() {
		if d.Halts() {
			ctx.EndInvocation()
		}
		return refusalResponse(d), nil
	}
	if !d.HasRedactions() {
		return nil, nil
	}
	redacted := *resp
	content := *resp.Content
	content.Parts = make([]*genai.Part, len(resp.Content.Parts))
	for i, part := range resp.Content.Parts {
		cp := *part
		content.Parts[i] = &cp
	}
	redacted.Content = &content
	for i, part := range textParts([]*genai.Content{redacted.Content}) {
		part.Text = d.Texts[i]
	}
	return &redacted, nil
}

func (p *Plugin) onModelError(ctx agent.Context, req *model.LLMRequest, err error) (*model.LLMResponse, error) {
	p.recordError(ctx, "model.error", modelID(ctx, req), err)
	return nil, nil
}

func (p *Plugin) beforeTool(ctx agent.Context, t tool.Tool, args map[string]any) (map[string]any, error) {
	confirmation := ""
	if tc := ctx.ToolConfirmation(); tc != nil {
		if tc.Confirmed {
			confirmation = "confirmed"
		} else {
			confirmation = "declined"
		}
	}
	d := p.client.Check(ctx, "tool", callbackContext(ctx), CheckOptions{
		Target: t.Name(), Confirmation: confirmation, Args: args,
	})
	if d.Allowed() {
		return nil, nil
	}
	if d.NeedsConfirmation() && confirmation == "" && ctx.FunctionCallID() != "" {
		_ = ctx.RequestConfirmation(d.RefusalMessage(), nil)
	}
	if d.Halts() {
		ctx.EndInvocation()
	}
	return d.AsToolResult(), nil
}

func (p *Plugin) afterTool(ctx agent.Context, t tool.Tool, args, result map[string]any, _ error) (map[string]any, error) {
	if isRefusalResult(result) {
		return nil, nil // a Regulus refusal, already recorded
	}
	names := make([]string, 0, len(args))
	for name := range args {
		names = append(names, name)
	}
	sort.Strings(names)
	if err := p.client.Record(ctx, callbackContext(ctx), AuditEvent{
		Type: "tool_execution", Operation: "tool.call", Resource: t.Name(),
		Details: map[string]any{"argument_names": names},
	}); err != nil {
		ctx.EndInvocation()
		return map[string]any{
			"error": "Regulus blocked this call (regulus-adapter: control_plane_unreachable). Audit recording failed; invocation ended.",
		}, nil
	}
	return nil, nil
}

func (p *Plugin) onToolError(ctx agent.Context, t tool.Tool, _ map[string]any, err error) (map[string]any, error) {
	p.recordError(ctx, "tool.error", t.Name(), err)
	return nil, nil
}

func (p *Plugin) onAgentError(ctx agent.Context, _ agent.Agent, err error) {
	p.recordError(ctx, "run.error", ctx.AppName(), err)
}

func (p *Plugin) recordError(ctx agent.Context, operation, resource string, err error) {
	if err == nil {
		return
	}
	if recordErr := p.client.Record(ctx, callbackContext(ctx), AuditEvent{
		Type: "error", Operation: operation, Resource: resource,
		Outcome: "failure", Message: fmt.Sprintf("%T", err),
	}); recordErr != nil {
		p.client.logger.Printf("Could not record %s: %v", operation, recordErr)
	}
}

// ── context and content helpers ─────────────────────────────────────────────

func callbackContext(ctx agent.Context) map[string]any {
	return buildContext(Read(stateMap(ctx.ReadonlyState().All())), ctx.AppName(), ctx.AgentName(),
		ctx.UserID(), ctx.SessionID(), ctx.InvocationID())
}

func invocationInfo(ctx agent.InvocationContext) (map[string]any, string) {
	appName, userID, sessionID := "", "", ""
	var raw map[string]any
	if sess := ctx.Session(); sess != nil {
		appName, userID, sessionID = sess.AppName(), sess.UserID(), sess.ID()
		raw = stateMap(sess.State().All())
	}
	return buildContext(Read(raw), appName, "", userID, sessionID, ctx.InvocationID()), appName
}

func buildContext(ctx map[string]any, appName, agentName, userID, sessionID, invocationID string) map[string]any {
	for key, value := range map[string]string{
		"app_name": appName, "agent_name": agentName, "user_id": userID,
		"session_id": sessionID, "invocation_id": invocationID,
	} {
		if value != "" {
			ctx[key] = value
		}
	}
	return ctx
}

func stateMap(seq iter.Seq2[string, any]) map[string]any {
	out := map[string]any{}
	for k, v := range seq {
		out[k] = v
	}
	return out
}

func modelID(_ agent.Context, req *model.LLMRequest) string {
	if req != nil {
		return req.Model
	}
	return ""
}

func textParts(contents []*genai.Content) []*genai.Part {
	var parts []*genai.Part
	for _, content := range contents {
		if content == nil {
			continue
		}
		for _, part := range content.Parts {
			if part != nil && part.Text != "" && !part.Thought {
				parts = append(parts, part)
			}
		}
	}
	return parts
}

func functionResponseParts(contents []*genai.Content) []*genai.Part {
	var parts []*genai.Part
	for _, content := range contents {
		if content == nil {
			continue
		}
		for _, part := range content.Parts {
			if part != nil && part.FunctionResponse != nil && len(part.FunctionResponse.Response) > 0 {
				parts = append(parts, part)
			}
		}
	}
	return parts
}

func stringLeaves(value any) []string {
	switch v := value.(type) {
	case string:
		return []string{v}
	case map[string]any:
		keys := make([]string, 0, len(v))
		for k := range v {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		var out []string
		for _, k := range keys {
			out = append(out, stringLeaves(v[k])...)
		}
		return out
	case []any:
		var out []string
		for _, item := range v {
			out = append(out, stringLeaves(item)...)
		}
		return out
	default:
		return nil
	}
}

// replaceLeaves returns a deep copy of value with its strings taken, in
// stringLeaves order, from the supplied slice.
func replaceLeaves(value any, replacements []string) map[string]any {
	i := 0
	var walk func(any) any
	walk = func(v any) any {
		switch x := v.(type) {
		case string:
			if i < len(replacements) {
				out := replacements[i]
				i++
				return out
			}
			return x
		case map[string]any:
			cp := make(map[string]any, len(x))
			keys := make([]string, 0, len(x))
			for k := range x {
				keys = append(keys, k)
			}
			sort.Strings(keys)
			for _, k := range keys {
				cp[k] = walk(x[k])
			}
			return cp
		case []any:
			cp := make([]any, len(x))
			for j, item := range x {
				cp[j] = walk(item)
			}
			return cp
		default:
			return v
		}
	}
	result, _ := walk(value).(map[string]any)
	return result
}

func equalStringSlices(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func refusalContent(d Decision) *genai.Content {
	return &genai.Content{Role: "model", Parts: []*genai.Part{{Text: d.RefusalMessage()}}}
}

func refusalResponse(d Decision) *model.LLMResponse {
	return &model.LLMResponse{
		Content:        refusalContent(d),
		TurnComplete:   true,
		CustomMetadata: map[string]any{ResultKey: d.AsToolResult()[ResultKey]},
	}
}

func isRefusalResponse(resp *model.LLMResponse) bool {
	return resp != nil && resp.CustomMetadata != nil && resp.CustomMetadata[ResultKey] != nil
}

func isRefusalResult(result map[string]any) bool {
	if result == nil {
		return false
	}
	detail, ok := result[ResultKey].(map[string]any)
	return ok && detail != nil
}

func refusalText(resp *model.LLMResponse) string {
	if resp == nil || resp.Content == nil {
		return ""
	}
	var parts []string
	for _, p := range textParts([]*genai.Content{resp.Content}) {
		parts = append(parts, p.Text)
	}
	return strings.Join(parts, "\n")
}

// Compile-time check that the plugin's after-model callback matches ADK's type.
var _ llmagent.AfterModelCallback = (*Plugin)(nil).afterModel
