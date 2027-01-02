package group.esploro.regulus.agents.security;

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
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The security credentials can be supplied as mounted files ({@code configtree:}), are masked in
 * Actuator output and never reach the logs.
 */
@ExtendWith(OutputCaptureExtension.class)
class RegulusSecuritySecretSanitizationTest {

    @TempDir
    Path configTree;

    private static final String API_KEY = "api-key-SENTINEL-1";
    private static final String TRUST_STORE_PASSWORD = "trust-store-password-SENTINEL-2";
    private static final String KEY_STORE_PASSWORD = "key-store-password-SENTINEL-3";

    @Test
    void secretsLoadFromConfigTreeAndAreMaskedInActuatorEndpoints(CapturedOutput output) throws Exception {
        // given — every secret is a file, as a Kubernetes Secret volume presents them
        writeSecret("regulus.ai.security.api-key.valid-keys[0]", API_KEY);
        writeSecret("regulus.ai.security.mtls.trust-store-password", TRUST_STORE_PASSWORD);
        writeSecret("regulus.ai.security.mtls.key-store-password", KEY_STORE_PASSWORD);

        ConfigurableApplicationContext context = startApp();
        try {
            // the values were bound from the mounted files
            SecurityProperties props = context.getBean(SecurityProperties.class);
            assertThat(props.getApiKey().getValidKeys()).containsExactly(API_KEY);
            assertThat(props.getMtls().getTrustStorePassword()).isEqualTo(TRUST_STORE_PASSWORD);
            assertThat(props.getMtls().getKeyStorePassword()).isEqualTo(KEY_STORE_PASSWORD);

            assertThat(get(context, "/actuator/info")).isNotBlank();
            assertThat(get(context, "/actuator/configprops"))
                    .contains("******")
                    .doesNotContain(API_KEY, TRUST_STORE_PASSWORD, KEY_STORE_PASSWORD);
            assertThat(get(context, "/actuator/env"))
                    .contains("******")
                    .doesNotContain(API_KEY, TRUST_STORE_PASSWORD, KEY_STORE_PASSWORD);
            assertThat(output.getAll())
                    .doesNotContain(API_KEY, TRUST_STORE_PASSWORD, KEY_STORE_PASSWORD);
        } finally {
            context.close();
        }
    }

    @Test
    void matchesCanonicalAndRelaxedSecretKeys() {
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.api-key.valid-keys")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.api-key.valid-keys[0]")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("REGULUS_AI_SECURITY_API_KEY_VALID_KEYS_0")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.apiKey.validKeys[0]")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.apikey.validkeys")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.mtls.trust-store-password")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("REGULUS_AI_SECURITY_MTLS_TRUST_STORE_PASSWORD")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.mtls.trustStorePassword")).isTrue();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.mtls.key-store-password")).isTrue();

        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.api-key.header-name")).isFalse();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.api-key.enabled")).isFalse();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.mtls.trust-store-path")).isFalse();
        assertThat(RegulusSecretSanitizingFunction.isSecretKey("regulus.ai.security.oauth2.provider")).isFalse();

        SanitizableData masked = new RegulusSecretSanitizingFunction()
                .apply(data("regulus.ai.security.api-key.valid-keys[0]", API_KEY));
        assertThat(masked.getValue()).isEqualTo(SanitizableData.SANITIZED_VALUE);
    }

    private static SanitizableData data(String key, Object value) {
        return new SanitizableData(new MapPropertySource("test", Map.of()), key, value);
    }

    private void writeSecret(String key, String value) throws IOException {
        Files.writeString(configTree.resolve(key), value);
    }

    /** {@code configtree:} needs a location whose path ends with a slash. */
    private String configTreeLocation() {
        return "configtree:" + configTree.toAbsolutePath().toString().replace('\\', '/') + "/";
    }

    private ConfigurableApplicationContext startApp() {
        return new SpringApplicationBuilder(TestApp.class)
                .web(WebApplicationType.SERVLET)
                .run(
                        "--server.port=0",
                        "--spring.config.import=" + configTreeLocation(),
                        "--regulus.ai.security.api-key.enabled=false",
                        "--regulus.ai.security.oauth2.enabled=false",
                        "--regulus.ai.security.rate-limit.enabled=false",
                        "--regulus.ai.security.mtls.enabled=false",
                        "--management.endpoints.web.exposure.include=health,info,configprops,env",
                        "--management.endpoint.configprops.show-values=always",
                        "--management.endpoint.env.show-values=always",
                        // unrelated agent auto-configurations have their own runtime requirements
                        "--spring.autoconfigure.exclude="
                                + "group.esploro.regulus.agents.autoconfigure.AiAgentsAutoConfiguration,"
                                + "group.esploro.regulus.agents.mcp.server.McpServerAutoConfiguration,"
                                + "group.esploro.regulus.agents.a2a.A2aAutoConfiguration"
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
