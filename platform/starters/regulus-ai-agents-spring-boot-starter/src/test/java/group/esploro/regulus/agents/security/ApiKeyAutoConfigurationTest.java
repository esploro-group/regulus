package group.esploro.regulus.agents.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class ApiKeyAutoConfigurationTest {

    private static final String LEGACY_KEY = "legacy-key-SENTINEL-1d9f3b7e5a2c8e4f";
    private static final String NEW_KEY = "new-key-SENTINEL-8a4c2e6f1b9d3e7a";

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SecurityAutoConfiguration.class))
        .withPropertyValues("regulus.ai.security.api-key.enabled=true");

    @Test
    void bindsHashedKeysWithScopesAndExpiry() {
        runner.withPropertyValues(
                "regulus.ai.security.api-key.keys[0].id=billing",
                "regulus.ai.security.api-key.keys[0].sha256=" + HashedApiKeyStore.sha256Hex(NEW_KEY),
                "regulus.ai.security.api-key.keys[0].scopes=mcp:invoke,a2a:invoke",
                "regulus.ai.security.api-key.keys[0].expires-at=2030-01-01T00:00:00Z")
            .run(ctx -> {
                assertThat(ctx).hasNotFailed().hasSingleBean(FilterRegistrationBean.class);
                ApiKeyPrincipal p = ctx.getBean(ApiKeyResolver.class).resolve(NEW_KEY).orElseThrow();
                assertThat(p.id()).isEqualTo("billing");
                assertThat(p.scopes()).containsExactlyInAnyOrder("mcp:invoke", "a2a:invoke");
                assertThat(p.expiresAt()).hasToString("2030-01-01T00:00:00Z");
            });
    }

    @Test
    void deprecatedValidKeysStillWorkAndLogAWarning(CapturedOutput output) {
        runner.withPropertyValues("regulus.ai.security.api-key.valid-keys[0]=" + LEGACY_KEY)
            .run(ctx -> {
                assertThat(ctx).hasNotFailed();
                assertThat(ctx.getBean(ApiKeyResolver.class).resolve(LEGACY_KEY)).isPresent();
                assertThat(output.getAll()).contains("valid-keys is deprecated").doesNotContain(LEGACY_KEY);
            });
    }

    @Test
    void malformedDigestFailsStartup() {
        runner.withPropertyValues(
                "regulus.ai.security.api-key.keys[0].id=bad",
                "regulus.ai.security.api-key.keys[0].sha256=xyz")
            .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void customResolverBeanReplacesTheDefaultStore() {
        runner.withBean(ApiKeyResolver.class,
                () -> key -> Optional.of(new ApiKeyPrincipal("gw", Set.of(), null)))
            .run(ctx -> {
                assertThat(ctx).hasNotFailed().doesNotHaveBean(HashedApiKeyStore.class);
                assertThat(ctx.getBean(ApiKeyResolver.class).resolve("x")).isPresent();
            });
    }
}
