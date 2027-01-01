package group.esploro.regulus.agents.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the JSON bytes the A2A agent card endpoint returns.
 *
 * <p>This is step 0 of the Spring Boot 4 upgrade (#432): it recorded the response of the
 * {@code /.well-known/agent.json} endpoint on Spring Boot 3.5.16 as a committed fixture, so the
 * upgrade to 4.2.1 must keep returning the same JSON. Spring Boot 4 serialises MVC responses
 * with Jackson 3, while the starters still declare Jackson 2 {@code ObjectMapper} beans, and a
 * change there would otherwise pass unnoticed.
 *
 * <p>The fixture was re-recorded on Spring Boot 4.2.1 (#449): Jackson 3 writes characters above
 * U+FFFF (the emoji in the agent card) unescaped, where Jackson 2 wrote a surrogate pair
 * ({@code \uD83D\uDE00}). The JSON is otherwise identical, as
 * {@link #springBoot35AndSpringBoot4CardsAreTheSameJson()} checks. The Boot 3.5.16 fixture is
 * kept as {@code /a2a/agent-card-spring-boot-3.5.json}. The byte-for-byte comparison includes
 * the key order of the {@code HashMap} the controller builds for the card: that order comes
 * from the string keys and is stable, unlike {@code Map.of}, which shuffles its iteration order
 * between JVM runs. The fixtures have no trailing newline; some editors add one on save, so if
 * this test fails with a single {@code \n} difference, remove the newline from the fixture
 * instead of trimming in the test.
 */
class A2aAgentCardJsonFixtureTest {

    @Test
    void agentCardJsonMatchesTheSpringBoot35Fixture() throws Exception {
        try (ConfigurableApplicationContext context = startApp();
             HttpClient client = HttpClient.newHttpClient()) {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();

            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/.well-known/agent.json"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Content-Type"))
                    .hasValueSatisfying(contentType -> assertThat(contentType).startsWith("application/json"));
            assertThat(response.body()).isEqualTo(readFixture("agent-card.json"));
        }
    }

    @Test
    void springBoot35AndSpringBoot4CardsAreTheSameJson() throws Exception {
        String springBoot35 = readFixture("agent-card-spring-boot-3.5.json");
        String springBoot4 = readFixture("agent-card.json");

        ObjectMapper objectMapper = new ObjectMapper();
        JsonNode springBoot35Json = objectMapper.readTree(springBoot35);
        JsonNode springBoot4Json = objectMapper.readTree(springBoot4);
        assertThat(springBoot4Json).isEqualTo(springBoot35Json);

        assertThat(springBoot4).isNotEqualTo(springBoot35);
        assertThat(springBoot35.replace("\\uD83D\\uDE00", "\ud83d\ude00")).isEqualTo(springBoot4);
    }

    private static ConfigurableApplicationContext startApp() {
        return new SpringApplicationBuilder(TestApp.class)
                .web(WebApplicationType.SERVLET)
                .run(
                        "--server.port=0",
                        "--regulus.ai.a2a.enabled=true",
                        "--regulus.ai.a2a.server.enabled=true"
                );
    }

    private static String readFixture(String name) throws IOException {
        try (InputStream in = A2aAgentCardJsonFixtureTest.class.getResourceAsStream("/a2a/" + name)) {
            assertThat(in).as("fixture /a2a/" + name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApp {

        /**
         * A fixed agent card, so the response does not depend on the random id
         * {@code A2aProperties.ServerConfig} generates when no server bean is declared.
         */
        @Bean
        A2aServer fixedA2aServer() {
            Map<String, Object> defaults = new LinkedHashMap<>();
            defaults.put("currency", "GBP");
            defaults.put("note", "He said \"hola\" and left");

            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("greeting", linkedMap("type", "string", "example", "Grüße 😀"));
            properties.put("count", linkedMap("type", "integer", "maximum", 10));
            properties.put("rate", linkedMap("type", "number", "minimum", 0.5));
            properties.put("limit", linkedMap("type", "number", "default", 100.0));
            properties.put("enabled", linkedMap("type", "boolean", "default", true));
            properties.put("tags", linkedMap("type", "array", "items", List.of("alpha", "beta")));
            properties.put("defaults", defaults);

            Map<String, Object> inputSchema = new LinkedHashMap<>();
            inputSchema.put("type", "object");
            inputSchema.put("properties", properties);
            inputSchema.put("required", List.of("greeting", "count"));

            A2aSkill skill = A2aSkill.builder()
                    .id("fixed-skill")
                    .name("Fixed skill")
                    .description("Escriv\u00e1 \"quoted\" text with \u00fc and an emoji \ud83d\ude00")
                    .inputSchema(inputSchema)
                    .outputSchema(linkedMap("type", "object"))
                    .build();

            Map<String, Object> authentication = new LinkedHashMap<>();
            authentication.put("schemes", List.of("bearer"));

            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("tier", "regulated");
            metadata.put("region", "eu-west-2");

            A2aAgent card = A2aAgent.builder()
                    .id("fixed-agent-id")
                    .name("Fixed Agent")
                    .description("Agent card with deterministic values")
                    .url("http://localhost:0")
                    .provider("Regulus")
                    .version("1.0.0")
                    .authentication(authentication)
                    .metadata(metadata)
                    .build();

            DefaultA2aServer server = new DefaultA2aServer(card);
            server.registerSkill(skill, (input, context) -> Map.of("ok", true));
            return server;
        }

        /** Insertion-ordered map, so the fixture does not depend on hash-based iteration order. */
        private static Map<String, Object> linkedMap(Object... keyValues) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (int i = 0; i < keyValues.length; i += 2) {
                map.put((String) keyValues[i], keyValues[i + 1]);
            }
            return map;
        }
    }
}
