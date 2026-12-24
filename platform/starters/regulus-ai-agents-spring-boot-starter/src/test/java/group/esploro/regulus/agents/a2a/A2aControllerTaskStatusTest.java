package group.esploro.regulus.agents.a2a;

import com.fasterxml.jackson.databind.ObjectMapper;
import group.esploro.regulus.agents.a2a.A2aClient.A2aTaskResponse;
import group.esploro.regulus.agents.a2a.A2aClient.A2aTaskStatus;
import group.esploro.regulus.agents.a2a.A2aClient.TaskState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ResourceLock(Resources.LOCALE)
class A2aControllerTaskStatusTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final A2aServer server = mock(A2aServer.class);
    private Locale original;
    private Locale originalDisplay;
    private Locale originalFormat;

    @BeforeEach
    void setTurkishLocale() {
        original = Locale.getDefault();
        originalDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        originalFormat = Locale.getDefault(Locale.Category.FORMAT);
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(original);
        Locale.setDefault(Locale.Category.DISPLAY, originalDisplay);
        Locale.setDefault(Locale.Category.FORMAT, originalFormat);
    }

    @ParameterizedTest
    @CsvSource({"PENDING, pending", "RUNNING, running", "COMPLETED, completed", "FAILED, failed", "CANCELLED, cancelled"})
    void taskGetReturnsAsciiStatusAndClientParsesIt(TaskState state, String expected) throws Exception {
        stubStatus(state);
        A2aServerController controller = new A2aServerController(server, objectMapper);

        Map<String, Object> response = controller.handleTaskRequest(request("tasks/get")).block(TIMEOUT);
        assertStatus(response, expected);

        String body = objectMapper.writeValueAsString(response);
        WebClient webClient = WebClient.builder()
            .exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
                .header("Content-Type", "application/json")
                .body(body)
                .build()))
            .build();

        assertThat(new HttpA2aClient(webClient, TIMEOUT)
            .getTaskStatus("http://agent.example", "t1")
            .get(5, TimeUnit.SECONDS)
            .state()).isEqualTo(state);
    }

    @ParameterizedTest
    @CsvSource({"PENDING, pending", "RUNNING, running", "COMPLETED, completed", "FAILED, failed", "CANCELLED, cancelled"})
    void taskSendReturnsAsciiStatus(TaskState state, String expected) {
        stubExecution(state);
        A2aServerController controller = new A2aServerController(server, objectMapper);

        assertStatus(controller.handleTaskRequest(request("tasks/send")).block(TIMEOUT), expected);
    }

    @ParameterizedTest
    @CsvSource({"PENDING, pending", "RUNNING, running", "COMPLETED, completed", "FAILED, failed", "CANCELLED, cancelled"})
    void taskStatusEventReturnsAsciiStatus(TaskState state, String expected) throws Exception {
        stubStatus(state);
        A2aStreamingController controller = new A2aStreamingController(server, objectMapper);

        ServerSentEvent<String> event = controller.streamTaskUpdates("t1").next().block(TIMEOUT);
        assertThat(event).isNotNull();
        assertThat(event.event()).isEqualTo("task_status");
        assertThat(objectMapper.readTree(event.data()).path("status").asText()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"PENDING, pending", "RUNNING, running", "COMPLETED, completed", "FAILED, failed", "CANCELLED, cancelled"})
    void streamingSendAndCompletionEventReturnAsciiStatus(TaskState state, String expected) throws Exception {
        stubExecution(state);
        when(server.getAgentCard()).thenReturn(A2aAgent.builder().id("agent").name("Agent").build());
        A2aStreamingController controller = new A2aStreamingController(server, objectMapper);

        CompletableFuture<ServerSentEvent<String>> completion = controller.streamEvents("client")
            .filter(event -> "task_completed".equals(event.event()))
            .next()
            .toFuture();

        try {
            Map<String, Object> response = controller.sendTaskWithStreaming(request("tasks/send"), "client").block(TIMEOUT);
            assertStatus(response, expected);
            ServerSentEvent<String> event = completion.get(5, TimeUnit.SECONDS);
            assertThat(objectMapper.readTree(event.data()).path("status").asText()).isEqualTo(expected);
        } finally {
            completion.cancel(true);
        }
    }

    private void stubStatus(TaskState state) {
        when(server.getTaskStatus("t1")).thenReturn(new A2aTaskStatus("t1", state, 0.5, "", List.of()));
    }

    private void stubExecution(TaskState state) {
        when(server.executeTask(any())).thenReturn(CompletableFuture.completedFuture(
            new A2aTaskResponse("t1", state, null, null, Map.of())));
    }

    private Map<String, Object> request(String method) {
        return Map.of("jsonrpc", "2.0", "id", "r1", "method", method,
            "params", Map.of("id", "t1", "skillId", "skill"));
    }

    private void assertStatus(Map<String, Object> response, String expected) {
        assertThat(response).isNotNull();
        assertThat(objectMapper.valueToTree(response).path("result").path("status").asText()).isEqualTo(expected);
    }
}
