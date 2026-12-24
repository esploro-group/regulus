# Custom Policy Guards

Regulus ships guards for the LEI (`require.LEI`), the purpose code (`require.PurposeCode`) and consent (`require.Consent`). Write your own guard when a business rule or a regulation needs a check they do not cover.

## Guard interface

A guard implements `group.esploro.regulus.policy.guard.PolicyGuard`:

```java
public interface PolicyGuard {

    /** The policy name that @RequirePolicy(policies = ...) refers to. */
    String getName();

    /** Check the context and return allow, or deny with the violations found. */
    PolicyResult evaluate(PolicyContext context);

    /** Whether this guard answers for the given policy name. */
    default boolean handles(String policyName) {
        return getName().equals(policyName);
    }

    /** Higher priority guards run first. */
    default int getPriority() {
        return 0;
    }
}
```

A guard does not throw to report a violation. It returns `PolicyResult.allow()`, or `PolicyResult.deny(...)` with one `PolicyViolation` or a list of them.

## A simple guard

This guard allows calls between 08:00 and 18:00 UK time. The `Clock` is injected so that a test can set the time.

```java
@Component
public class BusinessHoursGuard implements PolicyGuard {

    private static final ZoneId UK_ZONE = ZoneId.of("Europe/London");
    private static final LocalTime OPEN = LocalTime.of(8, 0);
    private static final LocalTime CLOSE = LocalTime.of(18, 0);

    private final Clock clock;

    public BusinessHoursGuard(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String getName() {
        return "business-hours";
    }

    @Override
    public PolicyResult evaluate(PolicyContext context) {
        LocalTime now = LocalTime.now(clock.withZone(UK_ZONE));

        if (now.isBefore(OPEN) || !now.isBefore(CLOSE)) {
            return PolicyResult.deny(PolicyViolation.builder()
                .policyName(getName())
                .violationType("OUTSIDE_BUSINESS_HOURS")
                .message("Service available 08:00 to 18:00 UK time only")
                .severity(PolicyViolation.Severity.MEDIUM)
                .correlationId(context.getCorrelationId().orElse(null))
                .build());
        }

        return PolicyResult.allow();
    }
}
```

Spring Boot does not provide a `Clock` bean, so declare one:

```java
@Bean
public Clock clock() {
    return Clock.systemUTC();
}
```

## Using a guard

Every `PolicyGuard` bean is registered with the `PolicyEnforcer`. Name the guard, by its `getName()`, on the methods it protects:

```java
@Service
public class PaymentService {

    @RequirePolicy(policies = {"require.LEI", "business-hours"})
    public String releasePayment(String paymentId) {
        return "released " + paymentId;
    }
}
```

`PolicyGuardAspect` evaluates the named guards before the method runs. If the result is a denial, it throws a `PolicyViolationException` that carries the violations, and the method does not run. A name that no guard answers to is a denial too (`UNKNOWN_POLICY`), so a typo blocks the call instead of skipping the check.

The aspect reads the context from `PolicyContextHolder`, which belongs to the current thread. Your application sets it, for example around the call:

```java
PolicyContext context = PolicyContext.builder()
    .legalEntityIdentifier("529900T8BM49AURSDO55")
    .userId("user-42")
    .correlationId("req-7f3a")
    .build();

PolicyContextHolder.withContext(context, () -> paymentService.releasePayment("p-1"));
```

## Reading the context

`PolicyContext` has a getter for each common value. `getUserId()`, `getPurposeCode()`, `getLegalEntityIdentifier()`, `getLawfulBasis()` and `getCorrelationId()` return an `Optional`, and `isConsentGranted()` returns a `boolean`. Anything else travels as an attribute: set it with `attribute(key, value)` on the builder and read it with `getAttribute(key, type)`, which is empty when the value is missing or has another type.

```java
@Component
public class InvestmentAdviceGuard implements PolicyGuard {

    @Override
    public String getName() {
        return "investment-advice";
    }

    @Override
    public PolicyResult evaluate(PolicyContext context) {
        List<PolicyViolation> violations = new ArrayList<>();

        if (!context.getAttribute("qualifiedAdviser", Boolean.class).orElse(false)) {
            violations.add(violation(context, "NO_QUALIFIED_ADVISER",
                "Investment advice needs a qualified adviser"));
        }
        if (!context.getAttribute("riskAssessment", Boolean.class).orElse(false)) {
            violations.add(violation(context, "NO_RISK_ASSESSMENT",
                "Investment advice needs a completed risk assessment"));
        }

        return violations.isEmpty() ? PolicyResult.allow() : PolicyResult.deny(violations);
    }

    private PolicyViolation violation(PolicyContext context, String type, String message) {
        return PolicyViolation.builder()
            .policyName(getName())
            .violationType(type)
            .message(message)
            .correlationId(context.getCorrelationId().orElse(null))
            .build();
    }
}
```

A missing attribute counts as "no" here, so forgetting to set it blocks the call.

## Calling an external service

Guards run on the calling thread, so give the client a short timeout. Decide what happens when the service does not answer. The safe default is to deny: a guard that allows calls while the check is down is not enforcing anything, and an outage becomes a way around it.

```java
@Component
public class FraudCheckGuard implements PolicyGuard {

    private static final int MAX_SCORE = 80;

    private final FraudClient fraudClient; // your own client, with a short timeout

    public FraudCheckGuard(FraudClient fraudClient) {
        this.fraudClient = fraudClient;
    }

    @Override
    public String getName() {
        return "fraud-check";
    }

    @Override
    public PolicyResult evaluate(PolicyContext context) {
        Optional<String> userId = context.getUserId();
        if (userId.isEmpty()) {
            return deny(context, "MISSING_USER", "Fraud check needs a user id");
        }

        int score;
        try {
            score = fraudClient.score(userId.get());
        } catch (RuntimeException e) {
            // Fail closed: without an answer we cannot say the call is safe.
            return deny(context, "FRAUD_CHECK_UNAVAILABLE", "Fraud check could not be completed");
        }

        return score > MAX_SCORE
            ? deny(context, "FRAUD_SCORE_TOO_HIGH", "Fraud score is above the limit")
            : PolicyResult.allow();
    }

    @Override
    public int getPriority() {
        return -10; // after the guards that only read the context
    }

    private PolicyResult deny(PolicyContext context, String type, String message) {
        return PolicyResult.deny(PolicyViolation.builder()
            .policyName(getName())
            .violationType(type)
            .message(message)
            .correlationId(context.getCorrelationId().orElse(null))
            .build());
    }
}
```

## Combining guards

There is no need to chain guards by hand. Inject the `PolicyEnforcer` and call the method that fits:

| Method | Allows when | Order |
| --- | --- | --- |
| `enforce(context, "a", "b")` | every named policy passes | as the names are listed |
| `enforceAny(context, "a", "b")` | at least one named policy passes | as the names are listed, stops at the first that passes |
| `enforceAll(context)` | every registered guard passes | highest `getPriority()` first |

```java
PolicyResult result = policyEnforcer.enforce(context, "business-hours", "fraud-check");
if (result.isDenied()) {
    throw new PolicyViolationException(result.getViolations());
}
```

`enforce` and `enforceAll` evaluate every guard even after one denies, so the result lists all the violations. On an annotation, `@RequirePolicy(policies = {"a", "b"}, mode = RequirePolicy.PolicyMode.ANY)` does the same as `enforceAny`.

## Testing

A guard is a plain object, so a test needs no Spring context:

```java
class BusinessHoursGuardTest {

    private final PolicyContext context = PolicyContext.builder().correlationId("test-1").build();

    @Test
    void allowsDuringBusinessHours() {
        assertThat(guardAt("2026-01-15T12:00:00Z").evaluate(context).isAllowed()).isTrue();
    }

    @Test
    void deniesAtNight() {
        PolicyResult result = guardAt("2026-01-15T22:00:00Z").evaluate(context);

        assertThat(result.isDenied()).isTrue();
        assertThat(result.getViolations())
            .extracting(PolicyViolation::violationType)
            .containsExactly("OUTSIDE_BUSINESS_HOURS");
    }

    private static BusinessHoursGuard guardAt(String instant) {
        return new BusinessHoursGuard(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }
}
```

## Best practices

1. **Check one thing per guard.** Combine guards with `@RequirePolicy` or the `PolicyEnforcer`.
2. **Deny when you cannot tell.** Treat a missing value or a failed lookup as a violation.
3. **Keep personal data out of messages.** Violation messages end up in exceptions and logs.
4. **Pass the correlation id on.** It ties a violation to the request it came from.
