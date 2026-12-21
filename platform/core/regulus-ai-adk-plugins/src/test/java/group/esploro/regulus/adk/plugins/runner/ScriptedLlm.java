package group.esploro.regulus.adk.plugins.runner;

import com.google.adk.models.BaseLlm;
import com.google.adk.models.BaseLlmConnection;
import com.google.adk.models.LlmRequest;
import com.google.adk.models.LlmResponse;
import com.google.genai.types.Content;
import com.google.genai.types.FunctionResponse;
import com.google.genai.types.Part;
import io.reactivex.rxjava3.core.Flowable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * An offline ADK model: replies from a script and records every request it receives, so a test
 * can show what reached the model (and that nothing did, when a control blocks the call).
 */
final class ScriptedLlm extends BaseLlm {

    private final Deque<LlmResponse> script = new ArrayDeque<>();
    private final List<LlmRequest> requests = Collections.synchronizedList(new ArrayList<>());

    ScriptedLlm(String modelName, LlmResponse... replies) {
        super(modelName);
        script.addAll(List.of(replies));
    }

    static LlmResponse text(String text) {
        return LlmResponse.builder()
                .content(Content.builder().role("model").parts(Part.fromText(text)).build())
                .build();
    }

    static LlmResponse callTool(String name, Map<String, Object> args) {
        return LlmResponse.builder()
                .content(Content.builder().role("model").parts(Part.fromFunctionCall(name, args)).build())
                .build();
    }

    @Override
    public Flowable<LlmResponse> generateContent(LlmRequest request, boolean stream) {
        requests.add(request);
        LlmResponse next = script.poll();
        return Flowable.just(next != null ? next : text("(script exhausted)"));
    }

    @Override
    public BaseLlmConnection connect(LlmRequest request) {
        throw new UnsupportedOperationException("live mode is not used in these tests");
    }

    List<LlmRequest> requests() {
        return List.copyOf(requests);
    }

    /** All text and tool results the model was sent, across every request. */
    String everythingSent() {
        return requests.stream()
                .flatMap(r -> r.contents().stream())
                .flatMap(c -> c.parts().orElse(List.of()).stream())
                .map(p -> p.text().orElse("")
                        + p.functionResponse().flatMap(FunctionResponse::response).map(Object::toString).orElse(""))
                .collect(Collectors.joining("\n"));
    }
}
