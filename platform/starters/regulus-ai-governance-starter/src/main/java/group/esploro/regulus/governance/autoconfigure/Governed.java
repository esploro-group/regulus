package group.esploro.regulus.governance.autoconfigure;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Annotation to mark methods that require governance policy enforcement.
 * Methods annotated with @Governed will have policy checks applied via AOP
 * (see {@link GovernanceInterceptor}).
 *
 * <p>The policy context is taken from a {@code PolicyContext} method argument, else from
 * {@code PolicyContextHolder}, else an empty context is used. Every {@code require*} flag
 * that is on demands the matching attribute from that context; if the attribute is absent
 * the call is a violation (blocked in enforce mode, audited in audit-only mode). Turn a
 * flag off for methods that do not need that attribute.</p>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Governed {

    /**
     * Whether LEI validation is required. When on, the context must carry a non-blank
     * Legal Entity Identifier and the registered {@code require.LEI} guard applies.
     * When off, violations from the {@code require.LEI} guard are ignored unless that
     * policy is named in {@link #policies()}.
     */
    boolean requireLei() default true;

    /**
     * Whether consent verification is required. When on, the context must show consent
     * as granted and not withdrawn, and the registered {@code require.Consent} guard applies.
     * Turn this off for processing under a lawful basis other than consent. When off,
     * violations from the {@code require.Consent} guard are ignored unless that policy is
     * named in {@link #policies()}.
     */
    boolean requireConsent() default true;

    /**
     * Whether purpose code validation is required. When on, the context must carry a
     * non-blank purpose code and the registered {@code require.PurposeCode} guard applies.
     * When off, violations from the {@code require.PurposeCode} guard are ignored unless that
     * policy is named in {@link #policies()}.
     */
    boolean requirePurposeCode() default true;

    /**
     * Custom policy names to apply (in addition to default guards). Each name is enforced
     * through {@code PolicyEnforcer.enforce}; a name with no registered guard is a violation.
     */
    String[] policies() default {};

    /**
     * Description for audit logging.
     */
    String description() default "";
}
