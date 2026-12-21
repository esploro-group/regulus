package group.esploro.regulus.observability.config;

import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.AuditLogger;
import group.esploro.regulus.observability.audit.integrity.AuditChain;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ObservabilityAutoConfigurationTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ObservabilityAutoConfiguration.class));

    @Test
    void registersAuditLoggerAndPropertiesWhenSpringIsPresent() {
        context.withPropertyValues("regulus.ai.observability.audit.sink=both")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(ObservabilityProperties.class);
                    assertThat(ctx).hasSingleBean(AuditLogger.class);
                    assertThat(ctx).doesNotHaveBean(AuditChain.class);
                    assertThat(ctx.getBean(ObservabilityProperties.class).getAudit().getSink()).isEqualTo("both");
                });
    }

    @Test
    void skipsBeansWhenObservabilityIsDisabled() {
        context.withPropertyValues(
                        "regulus.ai.observability.enabled=false",
                        "regulus.ai.observability.audit.integrity.enabled=true")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(AuditLogger.class);
                    assertThat(ctx).doesNotHaveBean(AuditChain.class);
                });
    }

    @Test
    void registersAuditChainWhenIntegrityIsEnabled() {
        context.withPropertyValues(
                        "regulus.ai.observability.audit.integrity.enabled=true",
                        "regulus.ai.observability.audit.integrity.chain-id=test-chain")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(AuditChain.class);
                    assertThat(ctx).hasSingleBean(AuditLogger.class);
                    assertThat(ctx.getBean(ObservabilityProperties.class).getAudit().getIntegrity().getChainId())
                            .isEqualTo("test-chain");
                });
    }

    @Test
    void registersRejectionHandlerBeansOnTheAuditLogger() {
        List<AuditEvent> received = new ArrayList<>();

        context.withBean(AuditLogger.RejectionHandler.class,
                        () -> (event, reason) -> received.add(event))
                .run(ctx -> {
                    AuditLogger logger = ctx.getBean(AuditLogger.class);

                    AuditEvent invalid = AuditEvent.builder()
                            .type(AuditEvent.EventType.LLM_CALL)
                            .correlationId(null)
                            .build();

                    logger.log(invalid);

                    assertThat(received).containsExactly(invalid);
                });
    }
}
