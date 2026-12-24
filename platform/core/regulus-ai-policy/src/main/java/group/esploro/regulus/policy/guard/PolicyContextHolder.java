package group.esploro.regulus.policy.guard;

import group.esploro.regulus.policy.model.PolicyContext;

/**
 * Thread-local holder for PolicyContext, enabling context propagation
 * through the request lifecycle without explicit parameter passing.
 */
public final class PolicyContextHolder {

    private static final ThreadLocal<PolicyContext> contextHolder = new ThreadLocal<>();

    private PolicyContextHolder() {
        // Utility class
    }

    /**
     * Set the current policy context for this thread.
     *
     * <p>The context stays bound until {@link #clear()} is called, so code that sets it must
     * clear it in a {@code finally} block, or use {@link #withContext}, which does so. Threads
     * are often pooled, and a context left bound would be seen by the next task on the thread.</p>
     */
    public static void setContext(PolicyContext context) {
        contextHolder.set(context);
    }

    /**
     * Get the current policy context for this thread.
     *
     * <p>When no context is set, this returns a new empty context that is <em>not</em> bound to
     * the thread: {@link #hasContext()} stays false, and values set on the returned object are
     * not seen by later calls. Bind a context with {@link #setContext} or {@link #withContext}.</p>
     *
     * @return the current context, or a new, unbound empty context if none is set
     */
    public static PolicyContext getContext() {
        PolicyContext context = contextHolder.get();
        return context != null ? context : new PolicyContext();
    }

    /**
     * Check if a context has been explicitly set.
     */
    public static boolean hasContext() {
        return contextHolder.get() != null;
    }

    /**
     * Clear the context for this thread.
     * Should be called at request completion to prevent memory leaks.
     */
    public static void clear() {
        contextHolder.remove();
    }

    /**
     * Execute a runnable with a specific context, restoring the previous context afterward.
     */
    public static void withContext(PolicyContext context, Runnable action) {
        PolicyContext previous = contextHolder.get();
        try {
            setContext(context);
            action.run();
        } finally {
            if (previous != null) {
                setContext(previous);
            } else {
                clear();
            }
        }
    }
}
