package group.esploro.regulus.agents.a2a;

import group.esploro.regulus.agents.a2a.A2aClient.TaskState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class HttpA2aClientTest {

    @ParameterizedTest
    @ValueSource(strings = {"\"rejected\"", "\"input-required\"", "\"auth-required\"", "\"unknown\"",
        "\"something-new\"", "null"})
    void rejectedUnknownAndNullStatusesAreFailed(String status) throws Exception {
        assertThat(stateFor("{\"status\":" + status + "}")).isEqualTo(TaskState.FAILED);
    }

    @ParameterizedTest
    @CsvSource({
        "submitted, PENDING",
        "working, RUNNING",
        "completed, COMPLETED",
        "canceled, CANCELLED"
    })
    void knownStatusesKeepTheirState(String status, TaskState expected) throws Exception {
        assertThat(stateFor("{\"status\":\"" + status + "\"}")).isEqualTo(expected);
    }

    @Test
    void missingStatusIsStillPending() throws Exception {
        assertThat(stateFor("{\"progress\":0.5}")).isEqualTo(TaskState.PENDING);
    }

    @Test
    void upperCaseStatusesParseUnderTurkishLocale() throws Exception {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertThat(stateFor("{\"status\":\"COMPLETED\"}")).isEqualTo(TaskState.COMPLETED);
            assertThat(stateFor("{\"status\":\"WORKING\"}")).isEqualTo(TaskState.RUNNING);
            assertThat(stateFor("{\"status\":\"FAILED\"}")).isEqualTo(TaskState.FAILED);
        } finally {
            Locale.setDefault(original);
        }
    }

    private static TaskState stateFor(String result) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":\"t1\",\"result\":" + result + "}";
        WebClient webClient = WebClient.builder()
            .exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
                .header("Content-Type", "application/json")
                .body(body)
                .build()))
            .build();
        return new HttpA2aClient(webClient, Duration.ofSeconds(5))
            .getTaskStatus("http://agent.example", "t1")
            .get()
            .state();
    }
}
