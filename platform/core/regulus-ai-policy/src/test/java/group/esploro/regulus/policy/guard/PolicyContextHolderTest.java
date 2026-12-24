package group.esploro.regulus.policy.guard;

import group.esploro.regulus.policy.model.PolicyContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PolicyContextHolder} keeps one request's context away from the next request on the same thread.
 */
class PolicyContextHolderTest {

    @BeforeEach
    @AfterEach
    void reset() {
        PolicyContextHolder.clear();
    }

    @Test
    void getContextWithoutABoundContextDoesNotBindOne() {
        PolicyContext context = PolicyContextHolder.getContext();

        assertThat(context).isNotNull();
        assertThat(context.isConsentGranted()).isFalse();
        assertThat(PolicyContextHolder.hasContext()).isFalse();
    }

    @Test
    void getContextWithoutABoundContextReturnsAFreshContextEachTime() {
        PolicyContext first = PolicyContextHolder.getContext();
        first.setConsentGranted(true);
        first.setUserId("user-1");
        first.setAttribute("consentStatus", "GRANTED");

        PolicyContext second = PolicyContextHolder.getContext();

        assertThat(second).isNotSameAs(first);
        assertThat(second.isConsentGranted()).isFalse();
        assertThat(second.getUserId()).isEmpty();
        assertThat(second.getAttributes()).isEmpty();
        assertThat(PolicyContextHolder.hasContext()).isFalse();
    }

    @Test
    void valuesFromOneRequestAreNotVisibleToTheNextOnTheSamePooledThread() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            // Request 1: reads the holder without binding a context and grants consent on what it gets.
            pool.submit(() -> PolicyContextHolder.getContext().setConsentGranted(true)).get();

            // Request 2 on the same thread sees no bound context and no consent.
            boolean[] seen = pool.submit(() -> new boolean[] {
                    PolicyContextHolder.hasContext(),
                    PolicyContextHolder.getContext().isConsentGranted()
            }).get();

            assertThat(seen[0]).as("hasContext").isFalse();
            assertThat(seen[1]).as("consentGranted").isFalse();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void withContextUnbindsTheContextAfterTheRequest() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            PolicyContext granted = PolicyContext.builder().consentGranted(true).build();
            pool.submit(() -> PolicyContextHolder.withContext(granted, () -> {
                assertThat(PolicyContextHolder.getContext()).isSameAs(granted);
            })).get();

            boolean[] seen = pool.submit(() -> new boolean[] {
                    PolicyContextHolder.hasContext(),
                    PolicyContextHolder.getContext().isConsentGranted()
            }).get();

            assertThat(seen[0]).as("hasContext").isFalse();
            assertThat(seen[1]).as("consentGranted").isFalse();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void withContextUnbindsEvenWhenTheActionThrows() {
        PolicyContext granted = PolicyContext.builder().consentGranted(true).build();

        try {
            PolicyContextHolder.withContext(granted, () -> {
                throw new IllegalStateException("boom");
            });
        } catch (IllegalStateException expected) {
            // fall through
        }

        assertThat(PolicyContextHolder.hasContext()).isFalse();
    }

    @Test
    void withContextRestoresAnOuterContext() {
        PolicyContext outer = PolicyContext.builder().userId("outer").build();
        PolicyContext inner = PolicyContext.builder().userId("inner").build();
        PolicyContextHolder.setContext(outer);

        PolicyContextHolder.withContext(inner,
                () -> assertThat(PolicyContextHolder.getContext()).isSameAs(inner));

        assertThat(PolicyContextHolder.getContext()).isSameAs(outer);
    }

    @Test
    void aBoundContextIsReturnedAsIs() {
        PolicyContext bound = PolicyContext.builder().userId("u").build();
        PolicyContextHolder.setContext(bound);

        assertThat(PolicyContextHolder.hasContext()).isTrue();
        assertThat(PolicyContextHolder.getContext()).isSameAs(bound);
    }
}
