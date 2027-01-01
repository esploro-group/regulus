package group.esploro.regulus.adk.spring;

import com.google.adk.agents.BaseAgent;
import com.google.adk.agents.LlmAgent;
import com.google.adk.agents.RunConfig;
import com.google.adk.events.Event;
import com.google.adk.models.BaseLlm;
import com.google.adk.models.BaseLlmConnection;
import com.google.adk.models.LlmRequest;
import com.google.adk.models.LlmResponse;
import com.google.adk.plugins.Plugin;
import com.google.adk.runner.Runner;
import com.google.genai.types.Content;
import com.google.genai.types.Part;
import group.esploro.regulus.adk.plugins.RegulusPlugins;
import group.esploro.regulus.adk.plugins.RegulusPrivacyPlugin;
import group.esploro.regulus.adk.plugins.RegulusState;
import io.reactivex.rxjava3.core.Flowable;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RegulusAdkAutoConfigurationTest {

    /** Offline model that echoes the last user text it was sent. */
    static final class EchoLlm extends BaseLlm {
        EchoLlm() { super("gemini-2.5-flash"); }

        @Override
        public Flowable<LlmResponse> generateContent(LlmRequest request, boolean stream) {
            List<Content> contents = request.contents();
            String last = contents.get(contents.size() - 1).parts().orElse(List.of()).get(0).text().orElse("");
            return Flowable.just(LlmResponse.builder()
                    .content(Content.builder().role("model").parts(Part.fromText("You said: " + last)).build())
                    .build());
        }

        @Override
        public BaseLlmConnection connect(LlmRequest request) { throw new UnsupportedOperationException(); }
    }

    final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RegulusAdkAutoConfiguration.class))
            .withPropertyValues(
                    "regulus.compliance.profiles=uk-gdpr",
                    "regulus.adk.name=starter-test",
                    "regulus.adk.session-service.location=europe-west2");

    @Test
    void anAgentBeanGetsARunnerWithTheRegulusPluginsInOrder() {
        context.withBean(BaseAgent.class, () -> LlmAgent.builder().name("assistant").model(new EchoLlm()).build())
                .run(ctx -> {
                    Runner runner = ctx.getBean(Runner.class);
                    assertThat(runner.appName()).isEqualTo("starter-test");
                    assertThat(runner.pluginManager().getPlugins()).extracting(Plugin::getName)
                            .containsExactlyElementsOf(RegulusPlugins.ORDER);

                    runner.sessionService().createSession("starter-test", "u1",
                            Map.<String, Object>of(RegulusState.PURPOSE_CODE, "account-servicing"), "s1").blockingGet();
                    List<Event> events = new ArrayList<>();
                    runner.runAsync("u1", "s1",
                                    Content.builder().role("user").parts(Part.fromText("my NINO is AB123456C")).build(),
                                    RunConfig.builder().build(), Map.of())
                            .blockingForEach(events::add);
                    String reply = events.get(events.size() - 1).stringifyContent();
                    assertThat(reply).contains("You said: my NINO is <NINO_1>").doesNotContain("AB123456C");
                });
    }

    @Test
    void aSessionLocationOutsideTheAllowlistStopsTheApplication() {
        context.withPropertyValues("regulus.adk.session-service.location=us-central1")
                .run(ctx -> assertThat(ctx).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("us-central1"));
    }

    @Test
    void noAgentBeanMeansNoRunnerButThePluginsAreStillAvailable() {
        context.run(ctx -> {
            assertThat(ctx).doesNotHaveBean(Runner.class);
            assertThat(ctx.getBean(RegulusPlugins.class).asList()).hasSize(RegulusPlugins.ORDER.size());
        });
    }

    @Test
    void theStarterEnablesTheDefaultPrivacyPatterns() {
        context.run(ctx -> assertThat(ctx.getBean(RegulusPrivacyPlugin.class).patterns())
                .extracting(RegulusPrivacyPlugin.NamedPattern::name)
                .contains("CARD_NUMBER")
                .containsExactlyElementsOf(RegulusPlugins.defaultPrivacy().patterns().stream()
                        .map(RegulusPrivacyPlugin.NamedPattern::name).toList()));
    }

    @Test
    void anApplicationRunnerIsLeftAlone() {
        Runner own = Runner.builder()
                .agent(LlmAgent.builder().name("mine").model(new EchoLlm()).build())
                .appName("own")
                .artifactService(new com.google.adk.artifacts.InMemoryArtifactService())
                .build();
        context.withBean(BaseAgent.class, () -> LlmAgent.builder().name("assistant").model(new EchoLlm()).build())
                .withBean(Runner.class, () -> own)
                .run(ctx -> assertThat(ctx.getBean(Runner.class)).isSameAs(own));
    }

    @Test
    void withoutAnOutboxDirTheAdapterIsNotWrapped() {
        context.withPropertyValues("regulus.grc.stdout=true")
                .run(ctx -> assertThat(adapters(ctx.getBean("regulusGrcAdapters", List.class)))
                        .singleElement()
                        .isInstanceOf(group.esploro.regulus.grc.adapter.StdoutAdapter.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void anOutboxDirWrapsEveryAdapterInReliableDeliveryAndCreatesItsDirectory(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path outboxDir) {
        String dir = outboxDir.toAbsolutePath().toString().replace('\\', '/');
        context.withPropertyValues(
                        "regulus.grc.stdout=true",
                        "regulus.grc.outbox-dir=" + dir,
                        "regulus.grc.outbox-drain-interval=100ms")
                .run(ctx -> {
                    List<group.esploro.regulus.grc.GrcEvidenceAdapter> adapters =
                            ctx.getBean("regulusGrcAdapters", List.class);
                    assertThat(adapters).singleElement()
                            .isInstanceOf(group.esploro.regulus.grc.delivery.ReliableEvidenceDelivery.class);
                    assertThat(outboxDir.resolve("stdout").resolve("pending")).isDirectory();
                    assertThat(outboxDir.resolve("stdout").resolve("dead-letter")).isDirectory();
                });
    }

    @SuppressWarnings("unchecked")
    private static List<group.esploro.regulus.grc.GrcEvidenceAdapter> adapters(Object bean) {
        return (List<group.esploro.regulus.grc.GrcEvidenceAdapter>) bean;
    }
}
