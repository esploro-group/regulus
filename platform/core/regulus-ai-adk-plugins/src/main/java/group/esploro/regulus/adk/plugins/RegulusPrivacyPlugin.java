package group.esploro.regulus.adk.plugins;

import com.google.adk.agents.CallbackContext;
import com.google.adk.models.LlmRequest;
import com.google.adk.models.LlmResponse;
import com.google.adk.plugins.BasePlugin;
import com.google.genai.types.Content;
import com.google.genai.types.FunctionResponse;
import com.google.genai.types.Part;
import group.esploro.regulus.privacy.Bic;
import group.esploro.regulus.privacy.Iban;
import group.esploro.regulus.privacy.UkAccountNumber;
import io.reactivex.rxjava3.core.Maybe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Detects and masks PII in prompts before they reach the model, and in model output before it
 * reaches the caller or the session.
 *
 * <p>Hooks used:
 * <ul>
 *   <li>{@code beforeModelCallback}: rewrites the text parts of the request in place, replacing
 *       matches with stable tokens (e.g. {@code <NINO_1>}); returns nothing, so the call goes on
 *       with the redacted request. Tool results going back to the model ({@code functionResponse}
 *       parts) are redacted too: every string value in the response, in nested maps and lists
 *       included. Function-call arguments are left alone, because tools need the real values.
 *       Token numbering is per request, shared by text and tool results; originals are not
 *       kept. The tool's own result and the session history are not changed.</li>
 *   <li>{@code afterModelCallback}: redacts the response text and returns the redacted response.
 *       Because ADK stops at the first plugin that returns a value, this plugin goes after the
 *       audit plugin (which only observes); see {@link RegulusPlugins}.</li>
 * </ul>
 *
 * <p>Each redaction is written to the audit trail with counts per pattern, never the matched text.
 *
 * <p>Default patterns shipped: UK NINO, IBAN, BIC, UK sort code, UK bank
 * account number, UK postcode, email address, NHS number. Add custom patterns via
 * {@link Builder#pattern(String, Pattern)}.
 *
 * <p>Maps to: GDPR / UK GDPR Art. 25 (privacy by design), Art. 5(1)(c)
 * (data minimisation); NHS DSPT 1.x; EU AI Act Art. 10 (data governance,
 * insofar as training data is concerned — Regulus addresses inference-time).
 */
public final class RegulusPrivacyPlugin extends BasePlugin {

    public static final String NAME = "regulus-privacy";
    static final String CLAUSE = "UK GDPR Art. 25";

    public enum BuiltInPattern {
        NINO,
        IBAN,
        BIC,
        SORT_CODE,
        UK_ACCOUNT_NUMBER,
        UK_POSTCODE,
        EMAIL,
        NHS_NUMBER
    }

    private final List<NamedPattern> patterns;
    private final Redactor redactor;

    private RegulusPrivacyPlugin(List<NamedPattern> patterns) {
        super(NAME);
        this.patterns = List.copyOf(patterns);
        this.redactor = new Redactor(this.patterns);
    }

    public static Builder withPatterns(BuiltInPattern... built) {
        Builder b = new Builder();
        for (BuiltInPattern p : built) b.builtin(p);
        return b;
    }

    public List<NamedPattern> patterns() { return patterns; }
    public Redactor redactor() { return redactor; }

    /** The audit decision for a set of redactions (an allow: the call proceeds, redacted). */
    public static ControlDecision redactionDecision(Map<String, Integer> counts) {
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        return ControlDecision.allow(NAME, "pii_redacted", "Redacted " + total + " PII match(es).", CLAUSE);
    }

    // ── ADK callbacks ────────────────────────────────────────────────────────

    @Override
    public Maybe<LlmResponse> beforeModelCallback(CallbackContext callbackContext, LlmRequest.Builder llmRequest) {
        return Maybe.defer(() -> {
            Redactor.Scope scope = redactor.newScope();
            List<Content> contents = llmRequest.build().contents();
            List<Content> redacted = new ArrayList<>(contents.size());
            boolean changed = false;
            for (Content content : contents) {
                Content r = redact(content, scope);
                changed |= r != content;
                redacted.add(r);
            }
            if (changed) {
                llmRequest.contents(redacted);
                CallContext ctx = AdkSupport.context(callbackContext);
                AdkSupport.record(callbackContext.invocationContext(), ctx, "model",
                        AdkSupport.modelId(callbackContext, llmRequest),
                        redactionDecision(scope.counts()), Map.of("redactions", scope.counts()));
            }
            return Maybe.empty();
        });
    }

    @Override
    public Maybe<LlmResponse> afterModelCallback(CallbackContext callbackContext, LlmResponse llmResponse) {
        return Maybe.defer(() -> {
            if (llmResponse.content().isEmpty()) return Maybe.empty();
            Redactor.Scope scope = redactor.newScope();
            Content original = llmResponse.content().get();
            Content redacted = redact(original, scope);
            if (redacted == original) return Maybe.empty();
            CallContext ctx = AdkSupport.context(callbackContext);
            AdkSupport.record(callbackContext.invocationContext(), ctx, "model_output",
                    AdkSupport.agentModel(callbackContext.invocationContext()),
                    redactionDecision(scope.counts()), Map.of("redactions", scope.counts()));
            return Maybe.just(AdkSupport.withContent(llmResponse, redacted));
        });
    }

    /**
     * Returns {@code content} itself if nothing matched, else a copy with redacted text parts and
     * function responses. Function calls (the tool's arguments) are never changed.
     */
    private static Content redact(Content content, Redactor.Scope scope) {
        List<Part> parts = content.parts().orElse(List.of());
        List<Part> out = new ArrayList<>(parts.size());
        boolean changed = false;
        for (Part part : parts) {
            if (part.text().isPresent()) {
                RedactionResult r = scope.redact(part.text().get());
                if (r.changed()) {
                    out.add(part.toBuilder().text(r.text()).build());
                    changed = true;
                    continue;
                }
            }
            Optional<FunctionResponse> fr = part.functionResponse();
            if (fr.isPresent() && fr.get().response().isPresent()) {
                Map<String, Object> response = fr.get().response().get();
                Object redacted = redactValue(response, scope);
                if (redacted != response) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> map = (Map<String, Object>) redacted;
                    out.add(part.toBuilder().functionResponse(fr.get().toBuilder().response(map).build()).build());
                    changed = true;
                    continue;
                }
            }
            out.add(part);
        }
        return changed ? content.toBuilder().parts(out).build() : content;
    }

    /**
     * Redacts the string leaves of a tool result, walking nested maps and lists. Returns
     * {@code value} itself if nothing matched, else a copy; the original is never modified.
     */
    private static Object redactValue(Object value, Redactor.Scope scope) {
        if (value instanceof String s) {
            RedactionResult r = scope.redact(s);
            return r.changed() ? r.text() : s;
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> out = new LinkedHashMap<>();
            boolean changed = false;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                Object v = redactValue(e.getValue(), scope);
                changed |= v != e.getValue();
                out.put(e.getKey(), v);
            }
            return changed ? out : map;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            boolean changed = false;
            for (Object item : list) {
                Object v = redactValue(item, scope);
                changed |= v != item;
                out.add(v);
            }
            return changed ? out : list;
        }
        return value;
    }

    /**
     * A detection rule. When {@code validator} is set, a regex match is only redacted if the
     * validator accepts the matched text (e.g. an NHS Number modulus-11 check).
     */
    public record NamedPattern(String name, Pattern pattern, Predicate<String> validator) {

        public NamedPattern(String name, Pattern pattern) {
            this(name, pattern, null);
        }

        boolean accepts(String match) {
            return validator == null || validator.test(match);
        }
    }

    public static final class Builder {

        private final List<NamedPattern> patterns = new ArrayList<>();

        public Builder builtin(BuiltInPattern p) {
            Predicate<String> validator = switch (p) {
                case IBAN -> Iban::isValid;
                case NHS_NUMBER -> NhsNumber::isValid;
                case BIC -> Bic::isValid;
                case UK_ACCOUNT_NUMBER -> UkAccountNumber::isValid;
                default -> null;
            };
            patterns.add(new NamedPattern(p.name(), BuiltInPatterns.regex(p), validator));
            return this;
        }

        public Builder pattern(String name, Pattern pattern) {
            patterns.add(new NamedPattern(name, pattern));
            return this;
        }

        public RegulusPrivacyPlugin build() {
            return new RegulusPrivacyPlugin(patterns);
        }
    }
}
