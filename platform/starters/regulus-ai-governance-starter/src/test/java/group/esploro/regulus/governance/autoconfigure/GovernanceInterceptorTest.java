package group.esploro.regulus.governance.autoconfigure;

import group.esploro.regulus.observability.audit.AuditLogger;
import group.esploro.regulus.policy.guard.PolicyEnforcer;
import group.esploro.regulus.policy.guard.PolicyGuard;
import group.esploro.regulus.policy.guard.PolicyViolationException;
import group.esploro.regulus.policy.model.PolicyResult;
import group.esploro.regulus.policy.model.PolicyViolation;
import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GovernanceInterceptorTest {

    private static final String KEY = "correlationId";

    private final ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
    private final GovernanceInterceptor interceptor =
            new GovernanceInterceptor(new PolicyEnforcer(List.of()), null, true);

    @Governed(requireLei = false, requireConsent = false, requirePurposeCode = false)
    void noPolicyChecks() {}

    @Governed(requireLei = false, requireConsent = false, requirePurposeCode = true)
    void purposeRequired() {}

    @BeforeEach
    void setUp() {
        // The MDC is thread-local and JUnit reuses the thread, so start and end every test clean.
        MDC.clear();
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void correlationIdIsSetInsideTheGovernedCall() throws Throwable {
        AtomicReference<String> inside = captureIdInsideProceed();

        interceptor.enforcePolicy(joinPoint, governed("noPolicyChecks"));

        assertThat(inside.get()).isNotBlank();
    }

    @Test
    void correlationIdCreatedByTheInterceptorIsRemovedAfterTheCall() throws Throwable {
        captureIdInsideProceed();

        interceptor.enforcePolicy(joinPoint, governed("noPolicyChecks"));

        assertThat(MDC.get(KEY)).isNull();
    }

    @Test
    void twoCallsOnTheSameThreadDoNotShareACorrelationId() throws Throwable {
        AtomicReference<String> inside = captureIdInsideProceed();

        interceptor.enforcePolicy(joinPoint, governed("noPolicyChecks"));
        String first = inside.get();
        interceptor.enforcePolicy(joinPoint, governed("noPolicyChecks"));

        assertThat(inside.get()).isNotEqualTo(first);
    }

    @Test
    void existingCorrelationIdIsUsedAndLeftAlone() throws Throwable {
        MDC.put(KEY, "abc");
        AtomicReference<String> inside = captureIdInsideProceed();

        interceptor.enforcePolicy(joinPoint, governed("noPolicyChecks"));

        assertThat(inside.get()).isEqualTo("abc");
        assertThat(MDC.get(KEY)).isEqualTo("abc");
    }

    @Test
    void correlationIdIsRemovedWhenTheGovernedMethodThrows() throws Throwable {
        when(joinPoint.proceed()).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> interceptor.enforcePolicy(joinPoint, governed("noPolicyChecks")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(MDC.get(KEY)).isNull();
    }

    @Test
    void existingCorrelationIdSurvivesWhenTheGovernedMethodThrows() throws Throwable {
        MDC.put(KEY, "abc");
        when(joinPoint.proceed()).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> interceptor.enforcePolicy(joinPoint, governed("noPolicyChecks")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(MDC.get(KEY)).isEqualTo("abc");
    }

    @Test
    void correlationIdIsRemovedWhenAPolicyViolationIsThrownInEnforceMode() throws Throwable {
        AuditLogger auditLogger = mock(AuditLogger.class);
        GovernanceInterceptor enforcing =
                new GovernanceInterceptor(new PolicyEnforcer(List.of(denyingGuard())), auditLogger, true);

        assertThatThrownBy(() -> enforcing.enforcePolicy(joinPoint, governed("purposeRequired")))
                .isInstanceOf(PolicyViolationException.class);

        // The violation was audited under a real id, and the id is gone afterwards.
        verify(auditLogger).logPolicyViolation(anyString(), eq("unknown"), eq("test-guard"), eq("TEST"), eq("denied"));
        assertThat(MDC.get(KEY)).isNull();
    }

    private AtomicReference<String> captureIdInsideProceed() throws Throwable {
        AtomicReference<String> inside = new AtomicReference<>();
        when(joinPoint.proceed()).thenAnswer(invocation -> {
            inside.set(MDC.get(KEY));
            return "ok";
        });
        return inside;
    }

    private Governed governed(String methodName) throws NoSuchMethodException {
        return getClass().getDeclaredMethod(methodName).getAnnotation(Governed.class);
    }

    private static PolicyGuard denyingGuard() {
        PolicyGuard guard = mock(PolicyGuard.class);
        when(guard.getName()).thenReturn("test-guard");
        when(guard.evaluate(any())).thenReturn(PolicyResult.deny(new PolicyViolation(
                "test-guard", "TEST", "denied", PolicyViolation.Severity.HIGH, Instant.now(), null)));
        return guard;
    }
}
