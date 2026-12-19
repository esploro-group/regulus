package group.esploro.regulus.identity.spi;

import group.esploro.regulus.identity.Claims;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderedIdentityAdaptersTest {

    private static final RequestContext CONTEXT =
            new RequestContext("https", Map.of(), Optional.empty(), Map.of());

    private record StubAdapter(String adapterId, int order, boolean recognizes, Identity identity,
                               boolean reject) implements IdentityAdapter {

        @Override
        public boolean recognizes(RequestContext context) {
            return recognizes;
        }

        @Override
        public Identity authenticate(RequestContext context) throws AuthenticationException {
            if (reject) {
                throw new AuthenticationException(adapterId + " rejected the credential");
            }
            return identity;
        }
    }

    private static Identity identityFrom(String adapterId) {
        return new Identity(
                new Principal("svc-1", "svc-1", Principal.PrincipalType.SERVICE),
                new Claims("acme", Jurisdiction.EU, Set.of(), Set.of(), Set.of(), Map.of()),
                new Identity.Provenance(adapterId, Instant.parse("2026-12-18T10:00:00Z"), null, null));
    }

    private static StubAdapter adapter(String id, int order, boolean recognizes, boolean reject) {
        return new StubAdapter(id, order, recognizes, identityFrom(id), reject);
    }

    @Test
    void sortsAdaptersByOrderKeepingRegistrationOrderOnTies() {
        OrderedIdentityAdapters composite = new OrderedIdentityAdapters(List.of(
                adapter("oidc", 100, true, false),
                adapter("workload", 75, true, false),
                adapter("mtls", 50, true, false),
                adapter("bravo", 75, true, false),
                adapter("alpha", 75, true, false)));

        assertThat(composite.adapters()).extracting(IdentityAdapter::adapterId)
                .containsExactly("mtls", "workload", "bravo", "alpha", "oidc");
    }

    @Test
    void delegatesToTheStrongestRecognizingAdapterAndKeepsItsProvenance() throws Exception {
        OrderedIdentityAdapters composite = new OrderedIdentityAdapters(List.of(
                adapter("oidc", 100, true, false),
                adapter("mtls", 50, true, false)));

        Identity identity = composite.authenticate(CONTEXT);

        assertThat(identity.provenance().adapterId()).isEqualTo("mtls");
        assertThat(composite.adapterId()).isEqualTo(OrderedIdentityAdapters.ADAPTER_ID);
    }

    @Test
    void skipsAdaptersThatDoNotRecognizeTheRequest() throws Exception {
        OrderedIdentityAdapters composite = new OrderedIdentityAdapters(List.of(
                adapter("oidc", 100, true, false),
                adapter("mtls", 50, false, false)));

        Identity identity = composite.authenticate(CONTEXT);

        assertThat(identity.provenance().adapterId()).isEqualTo("oidc");
    }

    @Test
    void doesNotFallThroughWhenTheChosenAdapterRejectsTheRequest() {
        OrderedIdentityAdapters composite = new OrderedIdentityAdapters(List.of(
                adapter("oidc", 100, true, false),
                adapter("mtls", 50, true, true)));

        assertThatThrownBy(() -> composite.authenticate(CONTEXT))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("mtls rejected");
    }

    @Test
    void failsWhenNoAdapterRecognizesTheRequest() {
        OrderedIdentityAdapters composite = new OrderedIdentityAdapters(List.of(
                adapter("mtls", 50, false, false),
                adapter("oidc", 100, false, false)));

        assertThat(composite.recognizes(CONTEXT)).isFalse();
        assertThatThrownBy(() -> composite.authenticate(CONTEXT))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("No registered IdentityAdapter");
    }

    @Test
    void legacyAdaptersWithDefaultRecognizesStillParticipate() throws Exception {
        IdentityAdapter legacy = new IdentityAdapter() {
            @Override
            public String adapterId() {
                return "legacy";
            }

            @Override
            public Identity authenticate(RequestContext context) {
                return identityFrom("legacy");
            }
        };

        OrderedIdentityAdapters composite = new OrderedIdentityAdapters(List.of(legacy));

        assertThat(composite.authenticate(CONTEXT).provenance().adapterId()).isEqualTo("legacy");
    }

    @Test
    void requiresAtLeastOneAdapter() {
        assertThatThrownBy(() -> new OrderedIdentityAdapters(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
