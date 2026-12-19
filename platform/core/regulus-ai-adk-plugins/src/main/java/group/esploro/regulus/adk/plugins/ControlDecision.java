package group.esploro.regulus.adk.plugins;

/**
 * The outcome of one Regulus control for one call. This is the single shape every control
 * returns, in-process and over the {@code regulus-server} API.
 *
 * <p>How each outcome reaches ADK (the mapping proposed in Discussions #19, question 2):
 * <ul>
 *   <li>{@link Outcome#BLOCK}: the call is replaced by a synthetic refusal (an {@code LlmResponse}
 *       for a model call, a tool result for a tool call, agent {@code Content} for an agent).
 *       The run continues, and the agent sees why.</li>
 *   <li>{@link Outcome#REQUIRE_CONFIRMATION}: a tool call asks for human confirmation through
 *       ADK's {@code ToolConfirmation}; a model call is refused with the reason, since ADK has no
 *       confirmation step for model calls.</li>
 *   <li>{@link Outcome#HALT}: the run ends (kill switch). The refusal is returned and the
 *       invocation is marked to end.</li>
 * </ul>
 *
 * @param outcome what happens to the call
 * @param control name of the control that decided, for example {@code regulus-policy}
 * @param code    stable machine-readable reason, for example {@code missing_purpose}
 * @param reason  human-readable reason
 * @param clause  the regulation clause the decision cites, if any
 */
public record ControlDecision(Outcome outcome, String control, String code, String reason, String clause) {

    public enum Outcome { ALLOW, BLOCK, REQUIRE_CONFIRMATION, HALT }

    /** An allow with no control attached. */
    public static final ControlDecision ALLOW = new ControlDecision(Outcome.ALLOW, null, null, null, null);

    public static ControlDecision allow(String control, String code, String reason, String clause) {
        return new ControlDecision(Outcome.ALLOW, control, code, reason, clause);
    }

    public static ControlDecision block(String control, String code, String reason, String clause) {
        return new ControlDecision(Outcome.BLOCK, control, code, reason, clause);
    }

    public static ControlDecision halt(String control, String code, String reason, String clause) {
        return new ControlDecision(Outcome.HALT, control, code, reason, clause);
    }

    public static ControlDecision requireConfirmation(String control, String code, String reason, String clause) {
        return new ControlDecision(Outcome.REQUIRE_CONFIRMATION, control, code, reason, clause);
    }

    /** Maps a {@link PolicyDecider} result onto a decision made by {@code control}. */
    public static ControlDecision fromPolicy(String control, PolicyDecision decision) {
        return switch (decision) {
            case PolicyDecision.Allow a -> ALLOW;
            case PolicyDecision.Block b -> block(control, b.code(), b.reason(), b.clauseCitation());
            case PolicyDecision.RequireConfirmation r -> requireConfirmation(control, r.code(), r.reason(), r.clauseCitation());
        };
    }

    public boolean isAllowed() {
        return outcome == Outcome.ALLOW;
    }

    /** The text the agent or the user sees in place of the refused call. */
    public String refusalMessage() {
        String verb = switch (outcome) {
            case HALT -> "stopped this run";
            case REQUIRE_CONFIRMATION -> "needs human confirmation before this call";
            default -> "blocked this call";
        };
        StringBuilder sb = new StringBuilder("Regulus ").append(verb)
                .append(" (").append(control).append(": ").append(code).append(").");
        if (reason != null) sb.append(' ').append(reason);
        if (clause != null) sb.append(" [").append(clause).append(']');
        return sb.toString();
    }
}
