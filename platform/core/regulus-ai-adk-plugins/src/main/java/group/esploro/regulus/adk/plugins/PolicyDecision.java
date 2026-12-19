package group.esploro.regulus.adk.plugins;

public sealed interface PolicyDecision {

    record Allow() implements PolicyDecision {}

    /** Block with a structured reason that lands in the audit trail. */
    record Block(String code, String reason, String clauseCitation) implements PolicyDecision {}

    /**
     * Require dual-control confirmation via ADK {@code ToolConfirmation} before proceeding.
     *
     * @param code           stable machine-readable reason
     * @param reason         human-readable reason
     * @param clauseCitation regulation clause the deciding rule cites, or null
     */
    record RequireConfirmation(String code, String reason, String clauseCitation) implements PolicyDecision {

        /** Convenience for callers that do not cite a clause. */
        public RequireConfirmation(String code, String reason) {
            this(code, reason, null);
        }
    }

    Allow ALLOW = new Allow();
}
