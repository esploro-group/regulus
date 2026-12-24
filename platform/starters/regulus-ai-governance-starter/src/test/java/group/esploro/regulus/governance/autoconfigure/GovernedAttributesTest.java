package group.esploro.regulus.governance.autoconfigure;

import group.esploro.regulus.observability.audit.AuditLogger;
import group.esploro.regulus.policy.guard.ConsentPolicyGuard;
import group.esploro.regulus.policy.guard.LeiPolicyGuard;
import group.esploro.regulus.policy.guard.PolicyContextHolder;
import group.esploro.regulus.policy.guard.PolicyEnforcer;
import group.esploro.regulus.policy.guard.PolicyGuard;
import group.esploro.regulus.policy.guard.PolicyViolationException;
import group.esploro.regulus.policy.guard.PurposeCodePolicyGuard;
import group.esploro.regulus.policy.model.PolicyContext;
import group.esploro.regulus.policy.model.PolicyResult;
import group.esploro.regulus.policy.model.PolicyViolation;
import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The attributes of {@link Governed} take effect: each {@code require*} flag demands its attribute,
 * {@code policies()} enforces the named policies, and a missing context fails closed.
 */
class GovernedAttributesTest {

    private static final String VALID_LEI = "5493001KJTIIGC8Y1R12";

    private final ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
    private final AuditLogger auditLogger = mock(AuditLogger.class);
    private final AtomicInteger proceeded = new AtomicInteger();

    @Governed
    void allDefaults() {}

    @Governed(requireLei = true, requireConsent = false, requirePurposeCode = false)
    void leiOnly() {}

    @Governed(requireLei = false, requireConsent = true, requirePurposeCode = false)
    void consentOnly() {}

    @Governed(requireLei = false, requireConsent = false, requirePurposeCode = true)
    void purposeOnly() {}

    @Governed(requireLei = false, requireConsent = false, requirePurposeCode = false)
    void nothingRequired() {}

    @Governed(requireLei = false, requireConsent = false, requirePurposeCode = false, policies = "custom.policy")
    void customPolicy() {}

    @Governed(requireLei = false, requireConsent = false, requirePurposeCode = false, policies = "not.registered")
    void unknownPolicy() {}

    @Governed(requireLei = false, requireConsent = false, requirePurposeCode = false, policies = "require.LEI")
    void leiByName() {}

    @BeforeEach
    void setUp() throws Throwable {
        MDC.clear();
        PolicyContextHolder.clear();
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
        when(joinPoint.proceed()).thenAnswer(invocation -> {
            proceeded.incrementAndGet();
            return "ok";
        });
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        PolicyContextHolder.clear();
    }

    // --- requireLei ---

    @Test
    void requireLeiBlocksWhenTheContextHasNoLei() {
        withArgs(PolicyContext.builder().userId("u1").build());

        assertBlocked("leiOnly", builtInEnforcer(), "MISSING_LEI");
        verify(auditLogger).logPolicyViolation(anyString(), eq("u1"), eq(LeiPolicyGuard.POLICY_NAME),
                eq("MISSING_LEI"), anyString());
    }

    @Test
    void requireLeiBlocksWithoutAnyGuardRegistered() {
        withArgs(PolicyContext.builder().build());

        assertBlocked("leiOnly", new PolicyEnforcer(List.of()), "MISSING_LEI");
    }

    @Test
    void requireLeiPassesWithAValidLei() throws Throwable {
        withArgs(PolicyContext.builder().legalEntityIdentifier(VALID_LEI).build());

        assertProceeds("leiOnly", builtInEnforcer());
    }

    @Test
    void requireLeiStillAppliesTheGuardsFormatCheck() {
        withArgs(PolicyContext.builder().legalEntityIdentifier("not-an-lei").build());

        assertThatThrownBy(() -> interceptor(builtInEnforcer(), true).enforcePolicy(joinPoint, governed("leiOnly")))
                .isInstanceOf(PolicyViolationException.class);
        assertThat(proceeded).hasValue(0);
    }

    // --- requirePurposeCode ---

    @Test
    void requirePurposeCodeBlocksWhenTheContextHasNoPurposeCode() {
        withArgs(PolicyContext.builder().build());

        assertBlocked("purposeOnly", new PolicyEnforcer(List.of()), "MISSING_PURPOSE_CODE");
    }

    @Test
    void requirePurposeCodeBlocksABlankPurposeCode() {
        withArgs(PolicyContext.builder().purposeCode("  ").build());

        assertBlocked("purposeOnly", new PolicyEnforcer(List.of()), "MISSING_PURPOSE_CODE");
    }

    @Test
    void requirePurposeCodePassesWithAValidPurposeCode() throws Throwable {
        withArgs(PolicyContext.builder().purposeCode("AML_KYC").build());

        assertProceeds("purposeOnly", builtInEnforcer());
    }

    // --- requireConsent ---

    @Test
    void requireConsentBlocksWhenConsentIsNotGranted() {
        withArgs(PolicyContext.builder().build());

        assertBlocked("consentOnly", builtInEnforcer(), "CONSENT_NOT_GRANTED");
    }

    @Test
    void requireConsentBlocksWhenConsentIsWithdrawn() {
        withArgs(PolicyContext.builder().consentGranted(true).attribute("consentStatus", "WITHDRAWN").build());

        assertBlocked("consentOnly", new PolicyEnforcer(List.of()), "CONSENT_WITHDRAWN");
    }

    @Test
    void requireConsentPassesWhenConsentIsGranted() throws Throwable {
        withArgs(PolicyContext.builder().consentGranted(true).build());

        assertProceeds("consentOnly", builtInEnforcer());
    }

    // --- flags off ---

    @Test
    void builtInGuardsWhoseFlagIsOffAreIgnored() throws Throwable {
        withArgs(PolicyContext.builder().build());

        assertProceeds("nothingRequired", builtInEnforcer());
    }

    @Test
    void otherRegisteredGuardsStillRunWhenAllFlagsAreOff() {
        withArgs(PolicyContext.builder().build());

        assertBlocked("nothingRequired", new PolicyEnforcer(List.of(guard("custom.policy", false))), "CUSTOM");
    }

    @Test
    void allDefaultsDemandEveryAttribute() {
        withArgs(PolicyContext.builder().build());

        assertBlocked("allDefaults", builtInEnforcer(), "MISSING_LEI", "MISSING_PURPOSE_CODE", "CONSENT_NOT_GRANTED");
    }

    @Test
    void allDefaultsPassWithACompleteContext() throws Throwable {
        withArgs(PolicyContext.builder()
                .legalEntityIdentifier(VALID_LEI)
                .purposeCode("PAYMENT_PROCESSING")
                .consentGranted(true)
                .build());

        assertProceeds("allDefaults", builtInEnforcer());
    }

    // --- policies() ---

    @Test
    void namedPolicyIsEnforced() {
        withArgs(PolicyContext.builder().build());
        PolicyGuard custom = guard("custom.policy", false);

        assertBlocked("customPolicy", new PolicyEnforcer(List.of(custom)), "CUSTOM");
    }

    @Test
    void namedPolicyThatPassesLetsTheCallThrough() throws Throwable {
        withArgs(PolicyContext.builder().build());

        assertProceeds("customPolicy", new PolicyEnforcer(List.of(guard("custom.policy", true))));
    }

    @Test
    void unregisteredNamedPolicyBlocks() {
        withArgs(PolicyContext.builder().build());

        assertBlocked("unknownPolicy", builtInEnforcer(), "UNKNOWN_POLICY");
    }

    @Test
    void builtInPolicyNamedExplicitlyAppliesEvenWithItsFlagOff() {
        withArgs(PolicyContext.builder().build());

        assertBlocked("leiByName", builtInEnforcer(), "MISSING_LEI");
    }

    @Test
    void aViolationReportedByTwoChecksIsAuditedOnce() {
        withArgs(PolicyContext.builder().build());

        assertBlocked("leiOnly", builtInEnforcer(), "MISSING_LEI");
        verify(auditLogger, times(1)).logPolicyViolation(anyString(), anyString(),
                eq(LeiPolicyGuard.POLICY_NAME), eq("MISSING_LEI"), anyString());
    }

    // --- context resolution ---

    @Test
    void noContextFailsClosedForAnyRequiredAttribute() {
        assertBlocked("allDefaults", new PolicyEnforcer(List.of()),
                "MISSING_LEI", "MISSING_PURPOSE_CODE", "CONSENT_NOT_GRANTED");
        verify(auditLogger, times(3)).logPolicyViolation(anyString(), eq("unknown"), anyString(), anyString(), anyString());
    }

    @Test
    void noContextFailsClosedForANamedPolicy() {
        assertBlocked("customPolicy", new PolicyEnforcer(List.of(guard("custom.policy", false))), "CUSTOM");
    }

    @Test
    void noContextWithNothingDemandedProceeds() throws Throwable {
        assertProceeds("nothingRequired", builtInEnforcer());
    }

    @Test
    void contextIsTakenFromTheHolderWhenNoArgumentCarriesOne() throws Throwable {
        PolicyContextHolder.setContext(PolicyContext.builder().legalEntityIdentifier(VALID_LEI).build());

        assertProceeds("leiOnly", builtInEnforcer());
    }

    @Test
    void valuesSetOnAnUnboundContextDoNotReachALaterCallOnTheSameThread() {
        // First request: code reads the holder without binding a context and sets consent on it.
        PolicyContextHolder.getContext().setConsentGranted(true);
        assertThat(PolicyContextHolder.hasContext()).isFalse();

        // Next request on the same thread: no context is bound, so consent is still missing.
        assertBlocked("consentOnly", builtInEnforcer(), "CONSENT_NOT_GRANTED");
    }

    @Test
    void contextBoundWithWithContextIsGoneForTheNextCall() throws Throwable {
        PolicyContext granted = PolicyContext.builder().consentGranted(true).build();
        PolicyContextHolder.withContext(granted, () -> {
            try {
                assertProceeds("consentOnly", builtInEnforcer());
            } catch (Throwable e) {
                throw new AssertionError(e);
            }
        });

        assertThat(PolicyContextHolder.hasContext()).isFalse();
        assertThatThrownBy(() -> interceptor(builtInEnforcer(), true).enforcePolicy(joinPoint, governed("consentOnly")))
                .isInstanceOfSatisfying(PolicyViolationException.class, e ->
                        assertThat(e.getViolations()).extracting(PolicyViolation::violationType)
                                .containsExactly("CONSENT_NOT_GRANTED"));
        assertThat(proceeded).hasValue(1);
    }

    @Test
    void argumentContextWinsOverTheHolder() {
        PolicyContextHolder.setContext(PolicyContext.builder().legalEntityIdentifier(VALID_LEI).build());
        withArgs(PolicyContext.builder().build());

        assertBlocked("leiOnly", builtInEnforcer(), "MISSING_LEI");
    }

    // --- enforce vs audit-only ---

    @Test
    void auditOnlyModeProceedsButAuditsEveryViolation() throws Throwable {
        withArgs(PolicyContext.builder().userId("u2").build());

        Object result = interceptor(builtInEnforcer(), false).enforcePolicy(joinPoint, governed("allDefaults"));

        assertThat(result).isEqualTo("ok");
        assertThat(proceeded).hasValue(1);
        verify(auditLogger).logPolicyViolation(anyString(), eq("u2"), eq(LeiPolicyGuard.POLICY_NAME),
                eq("MISSING_LEI"), anyString());
        verify(auditLogger).logPolicyViolation(anyString(), eq("u2"), eq(PurposeCodePolicyGuard.POLICY_NAME),
                eq("MISSING_PURPOSE_CODE"), anyString());
        verify(auditLogger).logPolicyViolation(anyString(), eq("u2"), eq(ConsentPolicyGuard.POLICY_NAME),
                eq("CONSENT_NOT_GRANTED"), anyString());
    }

    @Test
    void auditOnlyModeWithNoViolationAuditsNothing() throws Throwable {
        withArgs(PolicyContext.builder().legalEntityIdentifier(VALID_LEI).build());

        interceptor(builtInEnforcer(), false).enforcePolicy(joinPoint, governed("leiOnly"));

        assertThat(proceeded).hasValue(1);
        verify(auditLogger, never()).logPolicyViolation(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void enforceModeDoesNotCallTheMethodOnViolation() {
        withArgs(PolicyContext.builder().build());

        assertBlocked("purposeOnly", builtInEnforcer(), "MISSING_PURPOSE_CODE");
        assertThat(proceeded).hasValue(0);
    }

    // --- helpers ---

    private void assertBlocked(String method, PolicyEnforcer enforcer, String... expectedTypes) {
        assertThatThrownBy(() -> interceptor(enforcer, true).enforcePolicy(joinPoint, governed(method)))
                .isInstanceOfSatisfying(PolicyViolationException.class, e ->
                        assertThat(e.getViolations()).extracting(PolicyViolation::violationType)
                                .containsExactlyInAnyOrder(expectedTypes));
        assertThat(proceeded).hasValue(0);
    }

    private void assertProceeds(String method, PolicyEnforcer enforcer) throws Throwable {
        Object result = interceptor(enforcer, true).enforcePolicy(joinPoint, governed(method));
        assertThat(result).isEqualTo("ok");
        assertThat(proceeded).hasValue(1);
        verify(auditLogger, never()).logPolicyViolation(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    private GovernanceInterceptor interceptor(PolicyEnforcer enforcer, boolean enforceMode) {
        return new GovernanceInterceptor(enforcer, auditLogger, enforceMode);
    }

    private void withArgs(Object... args) {
        when(joinPoint.getArgs()).thenReturn(args);
    }

    private Governed governed(String methodName) throws NoSuchMethodException {
        return getClass().getDeclaredMethod(methodName).getAnnotation(Governed.class);
    }

    private static PolicyEnforcer builtInEnforcer() {
        return new PolicyEnforcer(List.of(new LeiPolicyGuard(), new PurposeCodePolicyGuard(), new ConsentPolicyGuard()));
    }

    private static PolicyGuard guard(String name, boolean allow) {
        return new PolicyGuard() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public PolicyResult evaluate(PolicyContext context) {
                return allow ? PolicyResult.allow() : PolicyResult.deny(PolicyViolation.builder()
                        .policyName(name)
                        .violationType("CUSTOM")
                        .message("custom denied")
                        .severity(PolicyViolation.Severity.HIGH)
                        .build());
            }
        };
    }
}
