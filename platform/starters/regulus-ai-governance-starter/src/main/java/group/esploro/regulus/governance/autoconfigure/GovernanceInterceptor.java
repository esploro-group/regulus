package group.esploro.regulus.governance.autoconfigure;

import group.esploro.regulus.observability.audit.AuditLogger;
import group.esploro.regulus.policy.guard.ConsentPolicyGuard;
import group.esploro.regulus.policy.guard.LeiPolicyGuard;
import group.esploro.regulus.policy.guard.PolicyContextHolder;
import group.esploro.regulus.policy.guard.PolicyEnforcer;
import group.esploro.regulus.policy.guard.PolicyViolationException;
import group.esploro.regulus.policy.guard.PurposeCodePolicyGuard;
import group.esploro.regulus.policy.model.PolicyContext;
import group.esploro.regulus.policy.model.PolicyViolation;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * AOP interceptor for governance policy enforcement.
 * Wraps {@link Governed} methods to apply policy checks before execution.
 *
 * <p>For each call the interceptor:</p>
 * <ol>
 *   <li>resolves the {@link PolicyContext}: a {@code PolicyContext} argument of the method,
 *       otherwise the context bound to {@link PolicyContextHolder}, otherwise an empty
 *       context (no user, no LEI, no purpose code, no consent);</li>
 *   <li>checks the attributes the annotation demands ({@link Governed#requireLei()},
 *       {@link Governed#requirePurposeCode()}, {@link Governed#requireConsent()}); a demanded
 *       attribute that the context does not carry is a violation;</li>
 *   <li>runs every registered guard ({@link PolicyEnforcer#enforceAll}), ignoring the
 *       built-in LEI, purpose-code and consent guards whose {@code require*} flag is off;</li>
 *   <li>runs every policy named in {@link Governed#policies()}
 *       ({@link PolicyEnforcer#enforce}); a name with no registered guard is a violation.</li>
 * </ol>
 *
 * <p>Every violation is audited. In enforce mode any violation blocks the call with a
 * {@link PolicyViolationException}; in audit-only mode the call proceeds.</p>
 */
@Aspect
public class GovernanceInterceptor {

    private static final Logger log = LoggerFactory.getLogger(GovernanceInterceptor.class);

    private final PolicyEnforcer policyEnforcer;
    private final AuditLogger auditLogger;
    private final boolean enforceMode;

    public GovernanceInterceptor(PolicyEnforcer policyEnforcer, AuditLogger auditLogger, boolean enforceMode) {
        this.policyEnforcer = policyEnforcer;
        this.auditLogger = auditLogger;
        this.enforceMode = enforceMode;
    }

    /**
     * Intercept methods annotated with @Governed.
     */
    @Around("@annotation(governed)")
    public Object enforcePolicy(ProceedingJoinPoint joinPoint, Governed governed) throws Throwable {
        String correlationId = MDC.get("correlationId");
        boolean createdCorrelationId = correlationId == null;
        if (createdCorrelationId) {
            correlationId = UUID.randomUUID().toString();
            MDC.put("correlationId", correlationId);
        }

        try {
            PolicyContext context = resolvePolicyContext(joinPoint);
            List<PolicyViolation> violations = evaluate(context, governed);

            if (!violations.isEmpty()) {
                log.warn("Policy violation detected: {}", violations);

                if (auditLogger != null) {
                    for (PolicyViolation violation : violations) {
                        auditLogger.logPolicyViolation(
                                correlationId,
                                context.getUserId().orElse("unknown"),
                                violation.policyName(),
                                violation.violationType(),
                                violation.message()
                        );
                    }
                }

                if (enforceMode) {
                    throw new PolicyViolationException(violations);
                }
            }

            return joinPoint.proceed();
        } finally {
            if (createdCorrelationId) {
                MDC.remove("correlationId");
            }
        }
    }

    private List<PolicyViolation> evaluate(PolicyContext context, Governed governed) {
        // Keyed by policy name and violation type so a check reported both here and by a guard is audited once.
        Map<String, PolicyViolation> violations = new LinkedHashMap<>();

        for (PolicyViolation violation : missingRequiredAttributes(context, governed)) {
            add(violations, violation);
        }

        Set<String> disabledBuiltIns = disabledBuiltInPolicies(governed);
        for (PolicyViolation violation : policyEnforcer.enforceAll(context).getViolations()) {
            if (!disabledBuiltIns.contains(violation.policyName())) {
                add(violations, violation);
            }
        }

        if (governed.policies().length > 0) {
            for (PolicyViolation violation : policyEnforcer.enforce(context, governed.policies()).getViolations()) {
                add(violations, violation);
            }
        }

        return new ArrayList<>(violations.values());
    }

    private static void add(Map<String, PolicyViolation> violations, PolicyViolation violation) {
        violations.putIfAbsent(violation.policyName() + '\u0000' + violation.violationType(), violation);
    }

    private static List<PolicyViolation> missingRequiredAttributes(PolicyContext context, Governed governed) {
        List<PolicyViolation> missing = new ArrayList<>();
        String correlationId = context.getCorrelationId().orElse(null);

        if (governed.requireLei() && isBlank(context.getLegalEntityIdentifier().orElse(null))) {
            missing.add(violation(LeiPolicyGuard.POLICY_NAME, "MISSING_LEI",
                    "Legal Entity Identifier (LEI) is required by @Governed but not provided",
                    correlationId));
        }

        if (governed.requirePurposeCode() && isBlank(context.getPurposeCode().orElse(null))) {
            missing.add(violation(PurposeCodePolicyGuard.POLICY_NAME, "MISSING_PURPOSE_CODE",
                    "Purpose code is required by @Governed but not provided",
                    correlationId));
        }

        if (governed.requireConsent()) {
            boolean withdrawn = context.getAttribute("consentStatus", String.class)
                    .map("WITHDRAWN"::equalsIgnoreCase)
                    .orElse(false);
            if (withdrawn) {
                missing.add(violation(ConsentPolicyGuard.POLICY_NAME, "CONSENT_WITHDRAWN",
                        "Consent for this operation has been withdrawn", correlationId));
            } else if (!context.isConsentGranted()) {
                missing.add(violation(ConsentPolicyGuard.POLICY_NAME, "CONSENT_NOT_GRANTED",
                        "Consent is required by @Governed but has not been granted", correlationId));
            }
        }

        return missing;
    }

    private static Set<String> disabledBuiltInPolicies(Governed governed) {
        Set<String> disabled = new HashSet<>();
        if (!governed.requireLei()) {
            disabled.add(LeiPolicyGuard.POLICY_NAME);
        }
        if (!governed.requirePurposeCode()) {
            disabled.add(PurposeCodePolicyGuard.POLICY_NAME);
        }
        if (!governed.requireConsent()) {
            disabled.add(ConsentPolicyGuard.POLICY_NAME);
        }
        // A built-in policy named explicitly in policies() still applies through enforce().
        return disabled;
    }

    private static PolicyViolation violation(String policyName, String type, String message, String correlationId) {
        return PolicyViolation.builder()
                .policyName(policyName)
                .violationType(type)
                .message(message)
                .severity(PolicyViolation.Severity.HIGH)
                .correlationId(correlationId)
                .build();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static PolicyContext resolvePolicyContext(ProceedingJoinPoint joinPoint) {
        Object[] args = joinPoint.getArgs();
        if (args != null) {
            for (Object arg : args) {
                if (arg instanceof PolicyContext context) {
                    return context;
                }
            }
        }

        if (PolicyContextHolder.hasContext()) {
            return PolicyContextHolder.getContext();
        }

        // No context available: evaluate against an empty one so that every demanded attribute is reported missing.
        return new PolicyContext();
    }
}
