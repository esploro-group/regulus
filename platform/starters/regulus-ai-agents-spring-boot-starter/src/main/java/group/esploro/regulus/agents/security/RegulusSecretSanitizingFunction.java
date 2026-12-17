package group.esploro.regulus.agents.security;

import org.springframework.boot.actuate.endpoint.SanitizableData;
import org.springframework.boot.actuate.endpoint.SanitizingFunction;

import java.util.Locale;
import java.util.Set;

/**
 * Masks the security credentials of {@link SecurityProperties} in Actuator output
 * ({@code env}, {@code configprops}): the API keys and the mTLS store passwords.
 *
 * <p>Matching ignores separators and case, because the same property is reported in several forms:
 * {@code regulus.ai.security.api-key.valid-keys[0]} in the environment endpoint,
 * {@code regulus.ai.security.apiKey.validKeys[0]} and
 * {@code regulus.ai.security.apikey.validkeys[0]} in the {@code configprops} endpoint, and
 * {@code REGULUS_AI_SECURITY_API_KEY_VALID_KEYS_0} as an environment variable.
 */
public final class RegulusSecretSanitizingFunction implements SanitizingFunction {

    private static final String API_KEY_PREFIX = normalize("regulus.ai.security.api-key.valid-keys");

    private static final Set<String> SECRET_KEYS = Set.of(
            normalize("regulus.ai.security.mtls.trust-store-password"),
            normalize("regulus.ai.security.mtls.key-store-password"));

    @Override
    public SanitizableData apply(SanitizableData data) {
        if (data.getValue() == null || !isSecretKey(data.getKey())) {
            return data;
        }
        return data.withSanitizedValue();
    }

    /**
     * Whether {@code key} names one of the security credentials, in any of the spellings Spring
     * uses. Covers both the whole {@code valid-keys} list and its indexed elements.
     */
    public static boolean isSecretKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = normalize(key);
        if (normalized.startsWith(API_KEY_PREFIX) || normalized.endsWith(API_KEY_PREFIX)) {
            return true;
        }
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
