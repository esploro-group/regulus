package group.esploro.regulus.adk.spring;

import com.sun.net.httpserver.HttpServer;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.actuate.endpoint.SanitizableData;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The GRC credentials can be supplied as mounted files ({@code configtree:}), are masked in
 * Actuator output and never reach the logs.
 */
@ExtendWith(OutputCaptureExtension.class)
class RegulusSecretSanitizationTest {

    @TempDir
    Path configTree;

    private static final String SN_PASSWORD = "sn-password-SENTINEL-1";
    private static final String ONETRUST_API_KEY = "onetrust-key-SENTINEL-2";
    private static final String METRICSTREAM_TOKEN = "metricstream-token-SENTINEL-3";
    private static final String WEBHOOK_HMAC_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private HttpServer webhookServer;

    @BeforeEach
    void startWebhookServer() throws IOException {
        webhookServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        webhookServer.createContext("/hook", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        webhookServer.start();
    }

    @AfterEach
    void stopWebhookServer() {
        if (webhookServer != null) {
            webhookServer.stop(0);
        }
    }

    @Test
    void secretsLoadFromConfigTreeAndAreMaskedInActuatorEndpoints(CapturedOutput output) throws Exception {
        // given — every secret is a file, as a Kubernetes Secret volume presents them
        writeSecret("regulus.grc.servicenow-irm.password", SN_PASSWORD);
        writeSecret("regulus.grc.servicenow-irm.username", "svc-regulus");
        writeSecret("regulus.grc.onetrust-ai-gov.api-key", ONETRUST_API_KEY);
        writeSecret("regulus.grc.metricstream.auth-token", METRICSTREAM_TOKEN);
        writeSecret("regulus.grc.webhook.hmac-key-hex", WEBHOOK_HMAC_KEY);

        ConfigurableApplicationContext context = startApp();
        try {
            // the values were bound from the mounted files
            RegulusAdkProperties props = context.getBean(RegulusAdkProperties.class);
            assertThat(props.getGrc().getServicenowIrm().getPassword()).isEqualTo(SN_PASSWORD);
            assertThat(props.getGrc().getOnetrustAiGov().getApiKey()).isEqualTo(ONETRUST_API_KEY);
            assertThat(props.getGrc().getMetricstream().getAuthToken()).isEqualTo(METRICSTREAM_TOKEN);
            assertThat(props.getGrc().getWebhook().getHmacKeyHex()).isEqualTo(WEBHOOK_HMAC_KEY);

            // and the adapters were built from them
            assertThat(context.getBean("regulusGrcAdapters", java.util.List.class))
                    .as("GRC adapters")
                    .hasSize(4);

            String configProps = get(context, "/actuator/configprops");
            String env = get(context, "/actuator/env");
            String info = get(context, "/actuator/info");

            assertThat(info).isNotBlank();
            assertThat(configProps)
                    .contains("******")
                    .doesNotContain(SN_PASSWORD, ONETRUST_API_KEY, METRICSTREAM_TOKEN, WEBHOOK_HMAC_KEY);
            assertThat(env)
                    .contains("******")
                    .doesNotContain(SN_PASSWORD, ONETRUST_API_KEY, METRICSTREAM_TOKEN, WEBHOOK_HMAC_KEY);
            assertThat(output.getAll())
                    .doesNotContain(SN_PASSWORD, ONETRUST_API_KEY, METRICSTREAM_TOKEN, WEBHOOK_HMAC_KEY);
        } finally {
            context.close();
        }
    }

    @Test
    void matchesCanonicalAndRelaxedSecretKeys() {
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.servicenow-irm.password")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("REGULUS_GRC_SERVICENOW_IRM_PASSWORD")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.servicenowIrm.password")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.servicenowirm.password")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.servicenow-irm.bearer-token")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.servicenowIrm.bearerToken")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.onetrust-ai-gov.api-key")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.onetrustAiGov.apiKey")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.metricstream.auth-token")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.metricstream.authToken")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.webhook.hmac-key-hex")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.webhook.hmacKeyHex")).isTrue();

        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.servicenow-irm.base-uri")).isFalse();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.servicenow-irm.username")).isFalse();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.grc.webhook.endpoint")).isFalse();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.adk.name")).isFalse();

        SanitizableData masked = new RegulusSecretSanitizingFunction()
                .apply(data("regulus.grc.webhook.hmac-key-hex", WEBHOOK_HMAC_KEY));
        assertThat(masked.getValue()).isEqualTo(SanitizableData.SANITIZED_VALUE);
    }

    private static SanitizableData data(String key, Object value) {
        return new SanitizableData(new MapPropertySource("test", Map.of()), key, value);
    }

    private void writeSecret(String key, String value) throws IOException {
        Files.writeString(configTree.resolve(key), value);
    }

    /** {@code configtree:} needs a {@code file:} location whose path ends with a slash. */
    private String configTreeLocation() {
        return "configtree:" + configTree.toAbsolutePath().toString().replace('\\', '/') + "/";
    }

    private ConfigurableApplicationContext startApp() {
        int webhookPort = webhookServer.getAddress().getPort();
        return new SpringApplicationBuilder(TestApp.class)
                .web(WebApplicationType.SERVLET)
                .run(
                        "--server.port=0",
                        "--spring.config.import=" + configTreeLocation(),
                        "--regulus.compliance.profiles=uk-gdpr",
                        "--regulus.adk.session-service.location=europe-west2",
                        "--regulus.grc.servicenow-irm.enabled=true",
                        "--regulus.grc.servicenow-irm.base-uri=https://servicenow.example",
                        "--regulus.grc.onetrust-ai-gov.enabled=true",
                        "--regulus.grc.onetrust-ai-gov.base-uri=https://onetrust.example",
                        "--regulus.grc.metricstream.enabled=true",
                        "--regulus.grc.metricstream.base-uri=https://metricstream.example",
                        "--regulus.grc.webhook.enabled=true",
                        "--regulus.grc.webhook.endpoint=http://127.0.0.1:" + webhookPort + "/hook",
                        "--management.endpoints.web.exposure.include=health,info,configprops,env",
                        "--management.endpoint.configprops.show-values=always",
                        "--management.endpoint.env.show-values=always"
                );
    }

    private String get(ConfigurableApplicationContext context, String path) throws Exception {
        int port = ((WebServerApplicationContext) context).getWebServer().getPort();
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path + " -> " + response.body()).isEqualTo(200);
        return response.body();
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApp {
    }
}
