package group.esploro.regulus.langchain4j;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.guardrail.InputGuardrailResult;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import group.esploro.regulus.privacy.filter.PiiPatternFilter;
import group.esploro.regulus.privacy.model.RedactionResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RegulusRedactionGuardrailsTest {

    interface Assistant {
        String chat(String userMessage);
    }

    @Test
    void aUserMessageWithAnIbanAndUkAccountReachesTheModelRedacted() {
        RecordingChatModel model = new RecordingChatModel("acknowledged");
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(model)
                .inputGuardrails(new RegulusRedactionInputGuardrail())
                .build();

        assertThat(assistant.chat("Pay IBAN GB82 WEST 1234 5698 7654 32, account 31926819"))
                .isEqualTo("acknowledged");
        assertThat(model.receivedUserMessages).containsExactly(
                "Pay IBAN [IBAN:redacted], account [ACCT:********]");
    }

    @Test
    void aMessageWithNoPersonalDataPassesThroughWithoutRewrite() {
        RecordingChatModel model = new RecordingChatModel("no PII here");
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(model)
                .inputGuardrails(new RegulusRedactionInputGuardrail())
                .outputGuardrails(new RegulusRedactionOutputGuardrail())
                .build();

        InputGuardrailResult input = new RegulusRedactionInputGuardrail()
                .validate(UserMessage.from("Please explain settlement"));
        OutputGuardrailResult output = new RegulusRedactionOutputGuardrail()
                .validate(AiMessage.from("no PII here"));
        assertThat(input.isSuccess()).isTrue();
        assertThat(input.hasRewrittenResult()).isFalse();
        assertThat(output.isSuccess()).isTrue();
        assertThat(output.hasRewrittenResult()).isFalse();

        assertThat(assistant.chat("Please explain settlement")).isEqualTo("no PII here");
        assertThat(model.receivedUserMessages).containsExactly("Please explain settlement");
    }

    @Test
    void aModelAnswerWithAValidNhsNumberIsRedactedForTheCaller() {
        RecordingChatModel model = new RecordingChatModel("Patient NHS 943 476 5919 confirmed");
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(model)
                .outputGuardrails(new RegulusRedactionOutputGuardrail())
                .build();

        assertThat(assistant.chat("Check the patient record"))
                .isEqualTo("Patient NHS [NHS_NUMBER:redacted] confirmed");
    }

    @Test
    void ordinaryCapitalisedWordsAndCompactDatesAreNotRedacted() {
        RecordingChatModel model = new RecordingChatModel("PLEASE CONFIRM THE TRANSFER on 20261214");
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(model)
                .inputGuardrails(new RegulusRedactionInputGuardrail())
                .outputGuardrails(new RegulusRedactionOutputGuardrail())
                .build();

        assertThat(assistant.chat("Report date 20261214, settled"))
                .isEqualTo("PLEASE CONFIRM THE TRANSFER on 20261214");
        assertThat(model.receivedUserMessages).containsExactly("Report date 20261214, settled");
    }

    @Test
    void aThrowingFilterFailsClosedForInputAndOutputWithoutLeakingText() {
        PiiPatternFilter broken = new PiiPatternFilter() {
            @Override
            public RedactionResult redact(String content) {
                throw new IllegalStateException("secret " + content);
            }
        };
        String sensitive = "account 31926819";

        InputGuardrailResult input = new RegulusRedactionInputGuardrail(broken)
                .validate(UserMessage.from(sensitive));
        OutputGuardrailResult output = new RegulusRedactionOutputGuardrail(broken)
                .validate(AiMessage.from(sensitive));

        assertThat(input.isFatal()).isTrue();
        assertThat(input.isSuccess()).isFalse();
        assertThat(input.asString()).doesNotContain(sensitive).doesNotContain("31926819");
        assertThat(output.isFatal()).isTrue();
        assertThat(output.isSuccess()).isFalse();
        assertThat(output.asString()).doesNotContain(sensitive).doesNotContain("31926819");
    }

    @Test
    void aMultiPartUserMessageFailsClosed() {
        InputGuardrailResult result = new RegulusRedactionInputGuardrail()
                .validate(UserMessage.from(
                        TextContent.from("account "), TextContent.from("31926819")));

        assertThat(result.isFatal()).isTrue();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.asString()).doesNotContain("31926819");
    }

    private static final class RecordingChatModel implements ChatModel {
        private final String answer;
        private final List<String> receivedUserMessages = new ArrayList<>();

        RecordingChatModel(String answer) {
            this.answer = answer;
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            request.messages().stream()
                    .filter(UserMessage.class::isInstance)
                    .map(message -> ((UserMessage) message).singleText())
                    .forEach(receivedUserMessages::add);
            return ChatResponse.builder().aiMessage(AiMessage.from(answer)).build();
        }
    }
}
