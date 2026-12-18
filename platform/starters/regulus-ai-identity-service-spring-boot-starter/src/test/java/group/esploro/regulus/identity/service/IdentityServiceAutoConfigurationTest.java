package group.esploro.regulus.identity.service;

import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter;
import group.esploro.regulus.identity.service.mtls.MtlsIdentityAutoConfiguration;
import group.esploro.regulus.identity.service.mtls.MtlsSecurityContextFilter;
import group.esploro.regulus.identity.service.workload.WorkloadIdentityAdapter;
import group.esploro.regulus.identity.service.workload.WorkloadIdentityAutoConfiguration;
import group.esploro.regulus.identity.service.workload.WorkloadSecurityContextFilter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class IdentityServiceAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    MtlsIdentityAutoConfiguration.class, WorkloadIdentityAutoConfiguration.class));

    @Test
    void adaptersAreOptIn() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(MtlsIdentityAdapter.class);
            assertThat(context).doesNotHaveBean(MtlsSecurityContextFilter.class);
            assertThat(context).doesNotHaveBean(WorkloadIdentityAdapter.class);
            assertThat(context).doesNotHaveBean(WorkloadSecurityContextFilter.class);
        });
    }

    @Test
    void mtlsConfigurationBindsMappingRulesAndRegistersTheFilter() {
        runner.withPropertyValues(
                        "regulus.identity.mtls.enabled=true",
                        "regulus.identity.mtls.rules[0].field=SAN_URI",
                        "regulus.identity.mtls.rules[0].pattern=spiffe://acme-bank\\.internal/ns/(?<tenant>[^/]+)/sa/(?<principal>[^/]+)",
                        "regulus.identity.mtls.rules[0].jurisdiction=EU_UK",
                        "regulus.identity.mtls.rules[0].roles[0]=regulus.killswitch.requester")
                .run(context -> {
                    assertThat(context).hasSingleBean(MtlsIdentityAdapter.class);
                    assertThat(context).hasSingleBean(MtlsSecurityContextFilter.class);
                    MtlsIdentityAdapter adapter = context.getBean(MtlsIdentityAdapter.class);
                    assertThat(adapter.adapterId()).isEqualTo("mtls");
                    assertThat(adapter.order()).isEqualTo(50);
                });
    }

    @Test
    void mtlsConfigurationFailsFastOnAnUnknownCertificateField() {
        runner.withPropertyValues(
                        "regulus.identity.mtls.enabled=true",
                        "regulus.identity.mtls.rules[0].field=SAN_IP",
                        "regulus.identity.mtls.rules[0].pattern=(?<principal>.+)",
                        "regulus.identity.mtls.rules[0].jurisdiction=UK")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining(
                            "Unsupported regulus.identity.mtls.rules[].field 'SAN_IP'");
                });
    }

    @Test
    void mtlsConfigurationRequiresAJurisdictionOnEveryRule() {
        runner.withPropertyValues(
                        "regulus.identity.mtls.enabled=true",
                        "regulus.identity.mtls.rules[0].field=SAN_URI",
                        "regulus.identity.mtls.rules[0].pattern=(?<principal>.+)")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseMessage(
                                    "regulus.identity.mtls.rules[].jurisdiction is required (EU, UK or EU_UK)");
                });
    }

    @Test
    void workloadConfigurationBindsPropertiesAndRegistersTheFilter() {
        runner.withPropertyValues(
                        "regulus.identity.workload.enabled=true",
                        "regulus.identity.workload.audience=https://agents.acme-bank.internal",
                        "regulus.identity.workload.tenant-id=acme-bank",
                        "regulus.identity.workload.jurisdiction=UK",
                        "regulus.identity.workload.roles[0]=regulus.killswitch.requester")
                .run(context -> {
                    assertThat(context).hasSingleBean(WorkloadIdentityAdapter.class);
                    assertThat(context).hasSingleBean(WorkloadSecurityContextFilter.class);
                    WorkloadIdentityAdapter adapter = context.getBean(WorkloadIdentityAdapter.class);
                    assertThat(adapter.adapterId()).isEqualTo("workload");
                    assertThat(adapter.order()).isEqualTo(75);
                });
    }

    @Test
    void workloadConfigurationRequiresAnAudience() {
        runner.withPropertyValues(
                        "regulus.identity.workload.enabled=true",
                        "regulus.identity.workload.tenant-id=acme-bank",
                        "regulus.identity.workload.jurisdiction=UK")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseMessage("audience is required");
                });
    }
}
