package group.esploro.regulus.examples.adk.quickstart;

import com.google.adk.models.BaseLlm;
import com.google.adk.models.BaseLlmConnection;
import com.google.adk.models.LlmRequest;
import com.google.adk.models.LlmResponse;
import com.google.genai.types.Content;
import com.google.genai.types.FunctionResponse;
import com.google.genai.types.Part;
import io.reactivex.rxjava3.core.Flowable;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An offline stand-in for Gemini, so the quickstart runs with no API key and no network.
 *
 * <ul>
 *   <li>After a tool result, it answers with the balance.</li>
 *   <li>If the user asks about a balance, it calls {@code getBalance}.</li>
 *   <li>Otherwise it repeats what it was sent, which shows what reached the model.</li>
 * </ul>
 * It remembers the last user text it received so the demo can print it.
 */
final class StubModel extends BaseLlm {

    private volatile String lastUserText = "";

    StubModel() {
        super("gemini-2.5-flash");
    }

    String lastUserText() {
        return lastUserText;
    }

    @Override
    public Flowable<LlmResponse> generateContent(LlmRequest request, boolean stream) {
        List<Content> contents = request.contents();
        Content last = contents.get(contents.size() - 1);
        List<Part> parts = last.parts().orElse(List.of());

        Optional<FunctionResponse> toolResult = parts.stream().flatMap(p -> p.functionResponse().stream()).findFirst();
        if (toolResult.isPresent()) {
            Object balance = toolResult.get().response().orElse(Map.of()).get("balance");
            return reply(Part.fromText("Your balance is " + balance + " GBP."));
        }

        String text = parts.stream().map(p -> p.text().orElse("")).reduce("", String::concat);
        lastUserText = text;
        if (text.toLowerCase().contains("balance")) {
            return reply(Part.fromFunctionCall("getBalance", Map.of("account", "current")));
        }
        return reply(Part.fromText("You said: " + text));
    }

    private static Flowable<LlmResponse> reply(Part part) {
        return Flowable.just(LlmResponse.builder()
                .content(Content.builder().role("model").parts(part).build())
                .build());
    }

    @Override
    public BaseLlmConnection connect(LlmRequest request) {
        throw new UnsupportedOperationException("The stub model does not support live mode");
    }
}
