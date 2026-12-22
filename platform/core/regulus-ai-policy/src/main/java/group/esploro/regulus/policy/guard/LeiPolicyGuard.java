package group.esploro.regulus.policy.guard;

import group.esploro.regulus.policy.model.PolicyContext;
import group.esploro.regulus.policy.model.PolicyResult;
import group.esploro.regulus.policy.model.PolicyViolation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Policy guard enforcing Legal Entity Identifier (LEI) requirements.
 * Validates presence and format of LEI according to ISO 17442, including its
 * ISO 7064 MOD 97-10 check digits.
 */
public class LeiPolicyGuard implements PolicyGuard {

    private static final Logger log = LoggerFactory.getLogger(LeiPolicyGuard.class);

    public static final String POLICY_NAME = "require.LEI";

    // ISO 17442 LEI format: 20 alphanumeric characters
    private static final Pattern LEI_PATTERN = Pattern.compile("^[A-Z0-9]{18}[0-9]{2}$");

    @Override
    public String getName() {
        return POLICY_NAME;
    }

    @Override
    public PolicyResult evaluate(PolicyContext context) {
        var lei = context.getLegalEntityIdentifier();

        if (lei.isEmpty()) {
            log.warn("LEI policy violation: LEI not provided. correlationId={}",
                context.getCorrelationId().orElse("unknown"));

            return PolicyResult.deny(PolicyViolation.builder()
                .policyName(POLICY_NAME)
                .violationType("MISSING_LEI")
                .message("Legal Entity Identifier (LEI) is required but not provided")
                .severity(PolicyViolation.Severity.HIGH)
                .correlationId(context.getCorrelationId().orElse(null))
                .build());
        }

        String leiValue = lei.get();

        if (!isValidLeiFormat(leiValue)) {
            log.warn("LEI policy violation: Invalid LEI format. lei={}, correlationId={}",
                maskLei(leiValue), context.getCorrelationId().orElse("unknown"));

            return PolicyResult.deny(PolicyViolation.builder()
                .policyName(POLICY_NAME)
                .violationType("INVALID_LEI_FORMAT")
                .message("Legal Entity Identifier (LEI) format is invalid per ISO 17442")
                .severity(PolicyViolation.Severity.HIGH)
                .correlationId(context.getCorrelationId().orElse(null))
                .build());
        }

        log.debug("LEI policy passed. correlationId={}", context.getCorrelationId().orElse("unknown"));
        return PolicyResult.allow();
    }

    @Override
    public int getPriority() {
        return 100; // High priority - validate early
    }

    private boolean isValidLeiFormat(String lei) {
        if (lei == null || lei.length() != 20) {
            return false;
        }
        String normalized = lei.toUpperCase(Locale.ROOT);
        if (!LEI_PATTERN.matcher(normalized).matches()) {
            return false;
        }
        // ISO 7064 MOD 97-10 (same scheme as IBAN): letters A=10 .. Z=35,
        // and the whole 20-character number must leave a remainder of 1.
        int remainder = 0;
        for (int i = 0; i < normalized.length(); i++) {
            int value = Character.digit(normalized.charAt(i), 36);
            remainder = (remainder * (value < 10 ? 10 : 100) + value) % 97;
        }
        return remainder == 1;
    }

    private String maskLei(String lei) {
        if (lei == null || lei.length() < 8) {
            return "****";
        }
        return lei.substring(0, 4) + "****" + lei.substring(lei.length() - 4);
    }
}
