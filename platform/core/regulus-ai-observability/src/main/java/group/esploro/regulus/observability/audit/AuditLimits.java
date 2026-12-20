package group.esploro.regulus.observability.audit;

/** Maximum lengths for the string fields of an audit event. */
public final class AuditLimits {

    public static final int EVENT_ID = 36;
    public static final int CORRELATION_ID = 36;
    public static final int USER_ID = 100;
    public static final int AGENT_ID = 100;
    public static final int MODEL_ID = 100;
    public static final int TOOL_NAME = 100;
    public static final int POLICY_DECISION = 100;
    public static final int LEI = 100;
    public static final int PURPOSE_CODE = 50;
    public static final int SOURCE_IP = 50;
    public static final int USER_AGENT = 200;

    private AuditLimits() {
    }
}
