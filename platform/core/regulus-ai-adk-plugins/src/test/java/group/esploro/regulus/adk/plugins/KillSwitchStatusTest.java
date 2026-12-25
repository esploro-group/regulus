package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KillSwitchStatusTest {

    /** A store that only knows on/off, as an implementation written before status() existed would. */
    private static final KillSwitchStore ON_OFF_ONLY = new KillSwitchStore() {
        @Override
        public boolean isActive(String scope) {
            return "on".equals(scope);
        }

        @Override
        public void activate(String scope, String operator, String reason) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean requestDeactivate(String scope, String operator, String reason) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void confirmDeactivate(String scope, String confirmingOperator) {
            throw new UnsupportedOperationException();
        }
    };

    @Test
    void aStoreThatOnlyKnowsOnAndOffReportsAnActiveScopeWithUnknownDetails() {
        assertThat(ON_OFF_ONLY.status("on")).contains(new KillSwitchStatus("on", null, null, null));
    }

    @Test
    void aStoreThatOnlyKnowsOnAndOffReportsNothingForAnInactiveScope() {
        assertThat(ON_OFF_ONLY.status("off")).isEmpty();
    }

    @Test
    void scopeIsRequired() {
        assertThatThrownBy(() -> new KillSwitchStatus(null, "ops-A", "drill", Instant.EPOCH))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("scope");
    }
}
