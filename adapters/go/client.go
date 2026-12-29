// Package regulusadk puts the Regulus controls into a Google ADK Go agent by
// calling the Regulus control plane (regulus-server) from ADK's plugin callbacks.
//
// Decisions are made by the server, which runs the same Java plugins a Java
// Runner uses. The adapter never re-implements a policy or a PII pattern; it
// fails closed whenever the control plane cannot be reached or answers with
// anything it cannot read.
package regulusadk

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math"
	"net"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"
)

const (
	DefaultURL      = "http://127.0.0.1:8787"
	DefaultTimeout  = 5 * time.Second
	MaxDecisionBody = 1 << 20
	AdapterControl  = "regulus-adapter"
	Unreachable     = "control_plane_unreachable"
	ResultKey       = "regulus"
)

var decisions = map[string]bool{
	"allow":                true,
	"block":                true,
	"require_confirmation": true,
	"halt":                 true,
}

// UnavailableError is returned when an audit event or an operator action cannot
// be recorded. The plugin returns it from its callback so the run stops.
type UnavailableError struct {
	Message string
}

func (e *UnavailableError) Error() string { return e.Message }

// Decision is the answer to POST /v1/check.
type Decision struct {
	Decision   string         `json:"decision"`
	Control    string         `json:"control,omitempty"`
	Code       string         `json:"code,omitempty"`
	Reason     string         `json:"reason,omitempty"`
	Clause     string         `json:"clause,omitempty"`
	Message    string         `json:"message,omitempty"`
	Texts      []string       `json:"texts"`
	Redactions map[string]int `json:"redactions"`
	Audit      map[string]any `json:"audit,omitempty"`
}

func (d Decision) Allowed() bool           { return d.Decision == "allow" }
func (d Decision) Halts() bool             { return d.Decision == "halt" }
func (d Decision) NeedsConfirmation() bool { return d.Decision == "require_confirmation" }
func (d Decision) HasRedactions() bool     { return len(d.Redactions) > 0 }

// RefusalMessage is the text shown to the model or the user for a refusal.
func (d Decision) RefusalMessage() string {
	if d.Message != "" {
		return d.Message
	}
	msg := fmt.Sprintf("Regulus blocked this call (%s: %s).", d.Control, d.Code)
	if d.Reason != "" {
		msg += " " + d.Reason
	}
	return strings.TrimSpace(msg)
}

// AsToolResult is the tool result for a refused call, matching the Java plugins.
func (d Decision) AsToolResult() map[string]any {
	detail := map[string]any{
		"decision": d.Decision,
		"control":  d.Control,
		"code":     d.Code,
	}
	if d.Reason != "" {
		detail["reason"] = d.Reason
	}
	if d.Clause != "" {
		detail["clause"] = d.Clause
	}
	return map[string]any{"error": d.RefusalMessage(), ResultKey: detail}
}

// DecisionFromJSON parses a /v1/check body strictly, rejecting shapes that
// could otherwise be coerced into plausible-looking data.
func DecisionFromJSON(body []byte) (Decision, error) {
	var raw map[string]json.RawMessage
	if err := json.Unmarshal(body, &raw); err != nil || raw == nil {
		return Decision{}, errors.New("a decision must be a JSON object")
	}
	var d Decision
	if err := decodeString(raw, "decision", &d.Decision); err != nil {
		return Decision{}, err
	}
	if !decisions[d.Decision] {
		return Decision{}, fmt.Errorf("unknown decision %q", d.Decision)
	}
	for _, field := range []struct {
		name string
		dest *string
	}{
		{"control", &d.Control}, {"code", &d.Code}, {"reason", &d.Reason},
		{"clause", &d.Clause}, {"message", &d.Message},
	} {
		if err := decodeString(raw, field.name, field.dest); err != nil {
			return Decision{}, err
		}
	}
	if v, ok := raw["texts"]; ok {
		if string(v) == "null" {
			return Decision{}, errors.New("texts must be a list of strings, not null")
		}
		if err := json.Unmarshal(v, &d.Texts); err != nil {
			return Decision{}, fmt.Errorf("texts must be a list of strings: %w", err)
		}
	}
	if v, ok := raw["redactions"]; ok {
		if string(v) == "null" {
			return Decision{}, errors.New("redactions must be a mapping of string to int, not null")
		}
		if err := json.Unmarshal(v, &d.Redactions); err != nil {
			return Decision{}, fmt.Errorf("redactions must be a mapping of string to int: %w", err)
		}
	}
	if v, ok := raw["audit"]; ok && string(v) != "null" {
		if err := json.Unmarshal(v, &d.Audit); err != nil || d.Audit == nil {
			return Decision{}, errors.New("audit must be a JSON object or null")
		}
	}
	if d.Texts == nil {
		d.Texts = []string{}
	}
	if d.Redactions == nil {
		d.Redactions = map[string]int{}
	}
	return d, nil
}

func decodeString(raw map[string]json.RawMessage, field string, dest *string) error {
	v, ok := raw[field]
	if !ok || string(v) == "null" {
		return nil
	}
	if err := json.Unmarshal(v, dest); err != nil {
		return fmt.Errorf("%s must be a string or null", field)
	}
	return nil
}

// DecisionUnreachable is the fail-closed decision used when the control plane
// cannot answer. Passing the sent texts keeps the response length aligned.
func DecisionUnreachable(why string, texts []string) Decision {
	reason := fmt.Sprintf("The Regulus control plane could not be reached (%s); failing closed.", why)
	message := fmt.Sprintf("Regulus blocked this call (%s: %s). %s", AdapterControl, Unreachable, reason)
	copied := append([]string{}, texts...)
	return Decision{
		Decision:   "block",
		Control:    AdapterControl,
		Code:       Unreachable,
		Reason:     reason,
		Message:    message,
		Texts:      copied,
		Redactions: map[string]int{},
	}
}

// Client calls the Regulus control-plane API. Check never returns an error:
// every failure becomes a fail-closed block decision. Record and the operator
// methods return an error on failure.
type Client struct {
	BaseURL string
	token   string
	Timeout time.Duration
	http    *http.Client
	logger  *log.Logger
}

// String and GoString keep the bearer token out of %v and %#v output,
// including test failure messages.
func (c *Client) String() string {
	return fmt.Sprintf("regulusadk.Client{BaseURL:%q, Token:%q, Timeout:%s}", c.BaseURL, "<redacted>", c.Timeout)
}

func (c *Client) GoString() string { return c.String() }

type Option func(*ClientOptions)

type ClientOptions struct {
	BaseURL    string
	Token      string
	Timeout    time.Duration
	HTTPClient *http.Client
	Logger     *log.Logger
}

func WithBaseURL(baseURL string) Option { return func(o *ClientOptions) { o.BaseURL = baseURL } }
func WithToken(token string) Option     { return func(o *ClientOptions) { o.Token = token } }
func WithTimeout(timeout time.Duration) Option {
	return func(o *ClientOptions) { o.Timeout = timeout }
}
func WithHTTPClient(h *http.Client) Option {
	return func(o *ClientOptions) { o.HTTPClient = h }
}
func WithLogger(l *log.Logger) Option { return func(o *ClientOptions) { o.Logger = l } }

// NewClient resolves settings from explicit options or REGULUS_SERVER_URL,
// REGULUS_SERVER_TOKEN and REGULUS_SERVER_TIMEOUT. An invalid setting returns
// an error rather than silently falling back.
func NewClient(opts ...Option) (*Client, error) {
	var o ClientOptions
	for _, opt := range opts {
		opt(&o)
	}
	baseURL, err := resolveBaseURL(o.BaseURL)
	if err != nil {
		return nil, err
	}
	token := o.Token
	if token == "" {
		token = os.Getenv("REGULUS_SERVER_TOKEN")
	}
	timeout, err := resolveTimeout(o.Timeout)
	if err != nil {
		return nil, err
	}
	httpClient := o.HTTPClient
	if httpClient == nil {
		httpClient = &http.Client{
			Timeout: timeout,
			// Python's httpx never follows redirects; a 3xx must be treated as
			// "not 200" so a POST cannot be replayed to another URL.
			CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
		}
	}
	logger := o.Logger
	if logger == nil {
		logger = log.Default()
	}
	return &Client{BaseURL: baseURL, token: token, Timeout: timeout, http: httpClient, logger: logger}, nil
}

func resolveBaseURL(explicit string) (string, error) {
	raw, source := explicit, "base_url"
	if explicit == "" {
		if env := os.Getenv("REGULUS_SERVER_URL"); env != "" {
			raw, source = env, "REGULUS_SERVER_URL"
		} else {
			raw, source = DefaultURL, "base_url"
		}
	}
	raw = strings.TrimRight(raw, "/")
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" {
		return "", fmt.Errorf("%s must be an http:// or https:// URL, got %q", source, raw)
	}
	if port := u.Port(); port != "" {
		n, err := strconv.Atoi(port)
		if err != nil || n < 1 || n > 65535 {
			return "", fmt.Errorf("%s must be an http:// or https:// URL with a valid port (1-65535), got %q", source, raw)
		}
	}
	return raw, nil
}

func resolveTimeout(explicit time.Duration) (time.Duration, error) {
	if explicit != 0 {
		if explicit < 0 {
			return 0, fmt.Errorf("timeout must be a positive number of seconds, got %s", explicit)
		}
		return explicit, nil
	}
	raw := os.Getenv("REGULUS_SERVER_TIMEOUT")
	if raw == "" {
		return DefaultTimeout, nil
	}
	seconds, err := strconv.ParseFloat(raw, 64)
	if err != nil || math.IsNaN(seconds) || math.IsInf(seconds, 0) || seconds <= 0 {
		return 0, fmt.Errorf("REGULUS_SERVER_TIMEOUT must be a positive number of seconds, got %q", raw)
	}
	if seconds > float64(math.MaxInt64)/float64(time.Second) {
		return 0, fmt.Errorf("REGULUS_SERVER_TIMEOUT overflows a duration, got %q", raw)
	}
	d := time.Duration(seconds * float64(time.Second))
	if d <= 0 {
		return 0, fmt.Errorf("REGULUS_SERVER_TIMEOUT is too small to represent, got %q", raw)
	}
	return d, nil
}

func unreachableLabel(err error) string {
	if errors.Is(err, context.DeadlineExceeded) {
		return "timeout"
	}
	if errors.Is(err, context.Canceled) {
		return "context canceled"
	}
	var netErr net.Error
	if errors.As(err, &netErr) && netErr.Timeout() {
		return "timeout"
	}
	return "connection error"
}

func (c *Client) do(req *http.Request) (*http.Response, error) {
	if c.token != "" {
		req.Header.Set("Authorization", "Bearer "+c.token)
	}
	req.Header.Set("Content-Type", "application/json")
	return c.http.Do(req)
}

// Health returns the control plane's /v1/health answer.
func (c *Client) Health(ctx context.Context) (map[string]any, error) {
	ctx, cancel := context.WithTimeout(ctx, c.Timeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.BaseURL+"/v1/health", nil)
	if err != nil {
		return nil, err
	}
	resp, err := c.do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return nil, &UnavailableError{Message: "Could not read health: " + err.Error()}
	}
	if resp.StatusCode != 200 {
		return nil, &UnavailableError{Message: fmt.Sprintf("Could not read health: HTTP %d", resp.StatusCode)}
	}
	var payload map[string]any
	if err := json.Unmarshal(body, &payload); err != nil || payload == nil {
		return nil, &UnavailableError{Message: "Could not read health: unreadable response"}
	}
	return payload, nil
}

type CheckOptions struct {
	Target       string
	Texts        []string
	Confirmation string
	Args         map[string]any
}

// Check runs the controls for one step. It never returns an error: on any
// failure it returns a fail-closed block decision.
func (c *Client) Check(ctx context.Context, phase string, callContext map[string]any, opts CheckOptions) Decision {
	ctx, cancel := context.WithTimeout(ctx, c.Timeout)
	defer cancel()
	body := map[string]any{"phase": phase, "context": callContext}
	if opts.Target != "" {
		body["target"] = opts.Target
	}
	if len(opts.Texts) > 0 {
		body["texts"] = opts.Texts
	}
	if opts.Confirmation != "" {
		body["confirmation"] = opts.Confirmation
	}
	if opts.Args != nil {
		body["args"] = opts.Args
	}
	payload, err := json.Marshal(body)
	if err != nil {
		return DecisionUnreachable("invalid request", opts.Texts)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.BaseURL+"/v1/check", bytes.NewReader(payload))
	if err != nil {
		return DecisionUnreachable("invalid request", opts.Texts)
	}
	resp, err := c.do(req)
	if err != nil {
		c.logger.Printf("Regulus control plane unreachable at %s: %v", c.BaseURL, err)
		return DecisionUnreachable(unreachableLabel(err), opts.Texts)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, MaxDecisionBody+1))
	if err != nil {
		return DecisionUnreachable("connection error", opts.Texts)
	}
	if len(raw) > MaxDecisionBody {
		c.logger.Printf("Regulus control plane sent an oversized answer (> %d bytes)", MaxDecisionBody)
		return DecisionUnreachable("oversized response", opts.Texts)
	}
	if resp.StatusCode != 200 {
		c.logger.Printf("Regulus control plane answered %d: %s", resp.StatusCode, string(raw[:min(len(raw), 500)]))
		return DecisionUnreachable("unexpected status", opts.Texts)
	}
	d, err := DecisionFromJSON(raw)
	if err != nil {
		c.logger.Printf("Regulus control plane sent an unreadable answer: %v", err)
		return DecisionUnreachable("unreadable response", opts.Texts)
	}
	if d.Allowed() && len(opts.Texts) > 0 && len(d.Texts) != len(opts.Texts) {
		return DecisionUnreachable("redacted text count mismatch", opts.Texts)
	}
	return d
}

// AuditEvent describes one action appended to the hash-chained audit trail.
type AuditEvent struct {
	Type      string
	Operation string
	Resource  string
	Outcome   string
	Message   string
	Details   map[string]any
}

// Record appends an audit event. Any failure returns an UnavailableError so
// the caller can stop the run rather than proceed unaudited.
func (c *Client) Record(ctx context.Context, callContext map[string]any, ev AuditEvent) error {
	ctx, cancel := context.WithTimeout(ctx, c.Timeout)
	defer cancel()
	body := map[string]any{
		"context":   callContext,
		"type":      ev.Type,
		"operation": ev.Operation,
		"outcome":   nonEmpty(ev.Outcome, "success"),
	}
	if ev.Resource != "" {
		body["resource"] = ev.Resource
	}
	if ev.Message != "" {
		body["message"] = ev.Message
	}
	if len(ev.Details) > 0 {
		body["details"] = ev.Details
	}
	payload, err := json.Marshal(body)
	if err != nil {
		return &UnavailableError{Message: "Could not record " + ev.Operation + ": " + err.Error()}
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.BaseURL+"/v1/audit/events", bytes.NewReader(payload))
	if err != nil {
		return &UnavailableError{Message: "Could not record " + ev.Operation + ": " + err.Error()}
	}
	resp, err := c.do(req)
	if err != nil {
		return &UnavailableError{Message: "Could not record " + ev.Operation + ": " + err.Error()}
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return &UnavailableError{Message: "Could not record " + ev.Operation + ": " + err.Error()}
	}
	if resp.StatusCode != 200 {
		return &UnavailableError{Message: fmt.Sprintf("Could not record %s: HTTP %d %s", ev.Operation, resp.StatusCode, string(raw[:min(len(raw), 200)]))}
	}
	var payloadOut map[string]any
	if err := json.Unmarshal(raw, &payloadOut); err != nil || payloadOut == nil {
		return &UnavailableError{Message: "Could not record " + ev.Operation + ": unreadable response"}
	}
	return nil
}

var killSwitchActions = map[string]string{
	"":           "read",
	"activate":   "activate",
	"deactivate": "request deactivation of",
	"confirm":    "confirm deactivation of",
}

// ValidateKillSwitchScope checks a scope before any request is sent.
func ValidateKillSwitchScope(scope string) error {
	valid := scope == "global"
	if !valid {
		prefix, target, ok := strings.Cut(scope, ":")
		valid = ok && (prefix == "app" || prefix == "tenant" || prefix == "agent") && strings.TrimSpace(target) != ""
	}
	if !valid || strings.TrimSpace(scope) != scope {
		return fmt.Errorf("invalid kill-switch scope %q; accepted forms: \"global\", \"app:<app_name>\", \"tenant:<tenant_id>\", \"agent:<agent_name>\"", scope)
	}
	return nil
}

func (c *Client) killSwitch(ctx context.Context, method, scope, action string, body map[string]any) (map[string]any, error) {
	ctx, cancel := context.WithTimeout(ctx, c.Timeout)
	defer cancel()
	if err := ValidateKillSwitchScope(scope); err != nil {
		return nil, err
	}
	path := c.BaseURL + "/v1/kill-switch/" + strings.ReplaceAll(url.PathEscape(scope), "%3A", ":")
	if action != "" {
		path += "/" + action
	}
	var reader io.Reader
	if body != nil {
		payload, err := json.Marshal(body)
		if err != nil {
			return nil, err
		}
		reader = bytes.NewReader(payload)
	}
	req, err := http.NewRequestWithContext(ctx, method, path, reader)
	if err != nil {
		return nil, err
	}
	resp, err := c.do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("HTTP %d: %s", resp.StatusCode, string(raw[:min(len(raw), 200)]))
	}
	var payload map[string]any
	if err := json.Unmarshal(raw, &payload); err != nil || payload == nil {
		return nil, fmt.Errorf("Could not %s kill switch %s: unreadable response", killSwitchActions[action], scope)
	}
	return payload, nil
}

func (c *Client) KillSwitch(ctx context.Context, scope string) (map[string]any, error) {
	return c.killSwitch(ctx, http.MethodGet, scope, "", nil)
}

func (c *Client) ActivateKillSwitch(ctx context.Context, scope, operator, reason string) (map[string]any, error) {
	return c.killSwitch(ctx, http.MethodPost, scope, "activate", killSwitchBody(operator, reason))
}

func (c *Client) RequestKillSwitchDeactivation(ctx context.Context, scope, operator, reason string) (map[string]any, error) {
	return c.killSwitch(ctx, http.MethodPost, scope, "deactivate", killSwitchBody(operator, reason))
}

func (c *Client) ConfirmKillSwitchDeactivation(ctx context.Context, scope, operator string) (map[string]any, error) {
	return c.killSwitch(ctx, http.MethodPost, scope, "confirm", map[string]any{"operator": operator})
}

func killSwitchBody(operator, reason string) map[string]any {
	body := map[string]any{"operator": operator}
	if reason != "" {
		body["reason"] = reason
	}
	return body
}

func nonEmpty(value, fallback string) string {
	if value == "" {
		return fallback
	}
	return value
}
