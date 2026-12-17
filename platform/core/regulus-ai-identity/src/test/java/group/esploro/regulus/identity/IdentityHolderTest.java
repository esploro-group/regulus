package group.esploro.regulus.identity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdentityHolderTest {

    private static Identity sampleIdentity(String id) {
        return new Identity(
                new Principal(id, "Alice", Principal.PrincipalType.HUMAN),
                new Claims(
                        "acme",
                        Jurisdiction.EU_UK,
                        Set.of("retail-support"),
                        Set.of("agent-operator"),
                        Set.of("contract", "legitimate-interest"),
                        Map.of("dept", "ops")),
                new Identity.Provenance("oidc", Instant.now(), null, "https://idp.example"));
    }

    @AfterEach
    void clearHolder() {
        IdentityHolder.clear();
    }

    @Test
    void withIdentityRestoresOuterIdentityAfterNestedCall() {
        Identity outer = sampleIdentity("outer");
        Identity inner = sampleIdentity("inner");

        IdentityHolder.withIdentity(outer, () -> {
            assertThat(IdentityHolder.get()).contains(outer);
            IdentityHolder.withIdentity(inner, () ->
                    assertThat(IdentityHolder.get()).contains(inner));
            assertThat(IdentityHolder.get()).contains(outer);
        });

        assertThat(IdentityHolder.get()).isEmpty();
    }

    @Test
    void withIdentityWithNothingBoundLeavesNothingBound() {
        assertThat(IdentityHolder.get()).isEmpty();

        IdentityHolder.withIdentity(sampleIdentity("temp"), () ->
                assertThat(IdentityHolder.get()).isPresent());

        assertThat(IdentityHolder.get()).isEmpty();
        assertThatThrownBy(IdentityHolder::require).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void withIdentityRestoresPreviousStateWhenBlockThrows() {
        Identity outer = sampleIdentity("outer");
        IdentityHolder.set(outer);

        assertThatThrownBy(() -> IdentityHolder.withIdentity(sampleIdentity("inner"), () -> {
            assertThat(IdentityHolder.get()).isPresent();
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class).hasMessage("boom");

        assertThat(IdentityHolder.get()).contains(outer);
    }

    @Test
    void withIdentityRemovesBindingWhenBlockThrowsAndNothingWasBound() {
        assertThatThrownBy(() -> IdentityHolder.withIdentity(sampleIdentity("inner"), () -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(IdentityHolder.get()).isEmpty();
    }

    @Test
    void identityDoesNotCrossThreads() throws InterruptedException {
        IdentityHolder.set(sampleIdentity("main-thread"));
        assertThat(IdentityHolder.get()).isPresent();

        AtomicReference<java.util.Optional<Identity>> otherThreadView = new AtomicReference<>();
        Thread thread = new Thread(() -> otherThreadView.set(IdentityHolder.get()));
        thread.start();
        thread.join();

        assertThat(otherThreadView.get()).isEmpty();
        assertThat(IdentityHolder.get()).isPresent();
    }
}
