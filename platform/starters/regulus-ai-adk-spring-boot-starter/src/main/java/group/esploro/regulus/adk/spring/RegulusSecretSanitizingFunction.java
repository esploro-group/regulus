package group.esploro.regulus.adk.spring;

import org.springframework.boot.actuate.endpoint.SanitizableData;
import org.springframework.boot.actuate.endpoint.SanitizingFunction;

import java.util.Locale;
import java.util.Set;

/**
 * Masks the GRC credentials of {@link RegulusAdkProperties} in Actuator output
 * ({@code environment}, {@code configprops}).
 *
 * <p>The keys come from the configuration property name, so the mask applies wherever the value
 * was supplied from: environment variables, mounted {@code configtree:} files or a secret manager.
 * Matching ignores separators and case, because the same property is reported in several forms:
 * {@code regulus.grc.servicenow-irm.password} in the environment endpoint,
 * {@code regulus.grc.servicenowIrm.password} and {@code regulus.grc.servicenowirm.password} in the
 * {@code configprops} endpoint, and {@code REGULUS_GRC_SERVICENOW_IRM_PASSWORD} as an environment
 * variable.
 */
public final class RegulusSecretSanitizingFunction implements SanitizingFunction {

    private static final Set<String> SECRET_KEYS = Set.of(
            normalize("regulus.grc.servicenow-irm.password"),
            normalize("regulus.grc.servicenow-irm.bearer-token"),
            normalize("regulus.grc.onetrust-ai-gov.api-key"),
            normalize("regulus.grc.metricstream.auth-token"),
            normalize("regulus.grc.webhook.hmac-key-hex"));

    @Override
    public SanitizableData apply(SanitizableData data) {
        if (data.getValue() == null || !isSecretKey(data.getKey())) {
            return data;
        }
        return data.withSanitizedValue();
    }

    /**
     * Whether {@code key} names one of the GRC credentials, in any of the spellings Spring uses.
     */
    public static boolean isSecretKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = normalize(key);
        for (String secret : SECRET_KEYS) {
            if (normalized.equals(secret) || normalized.endsWith(secret)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String key) {
        return key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "").replace(".", "");
    }
}
