package group.esploro.regulus.identity.spi;

import group.esploro.regulus.identity.Identity;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Tries registered {@link IdentityAdapter}s strongest first, ordered by
 * {@link IdentityAdapter#order()} then {@link IdentityAdapter#adapterId()}.
 *
 * <p>Only adapters that {@link IdentityAdapter#recognizes(RequestContext)}
 * the request are considered. The first one that recognizes it authenticates
 * it; another adapter earlier in the list is never skipped on failure because
 * a weaker credential must not rescue a rejected stronger one.
 *
 * <p>The minted {@link Identity} keeps the winning adapter's
 * {@code Provenance.adapterId()}, so audit records still name the protocol
 * that vouched for the caller rather than this composite.
 */
public final class OrderedIdentityAdapters implements IdentityAdapter {

    public static final String ADAPTER_ID = "ordered";

    private final List<IdentityAdapter> adapters;

    /**
     * @param adapters adapters to try; null entries are dropped; at least one
     *                 adapter is required
     */
    public OrderedIdentityAdapters(List<IdentityAdapter> adapters) {
        Objects.requireNonNull(adapters, "adapters");
        // Stable sort: adapters with the same order keep their registration order.
        this.adapters = adapters.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(IdentityAdapter::order))
                .toList();
        if (this.adapters.isEmpty()) {
            throw new IllegalArgumentException("at least one IdentityAdapter is required");
        }
    }

    @Override
    public String adapterId() {
        return ADAPTER_ID;
    }

    @Override
    public boolean recognizes(RequestContext context) {
        return adapters.stream().anyMatch(adapter -> adapter.recognizes(context));
    }

    @Override
    public Identity authenticate(RequestContext context) throws AuthenticationException {
        IdentityAdapter selected = adapters.stream()
                .filter(adapter -> adapter.recognizes(context))
                .findFirst()
                .orElseThrow(() -> new AuthenticationException(
                        "No registered IdentityAdapter recognizes the request"));
        return selected.authenticate(context);
    }

    /** The adapters in the order they are tried. */
    public List<IdentityAdapter> adapters() {
        return adapters;
    }
}
