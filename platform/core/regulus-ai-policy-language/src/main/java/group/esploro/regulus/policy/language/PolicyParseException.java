package group.esploro.regulus.policy.language;

/**
 * Thrown when a policy document cannot be read or fails validation. The message names the
 * file or document location and the offending field or rule.
 */
public class PolicyParseException extends RuntimeException {

    public PolicyParseException(String message) {
        super(message);
    }

    public PolicyParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
