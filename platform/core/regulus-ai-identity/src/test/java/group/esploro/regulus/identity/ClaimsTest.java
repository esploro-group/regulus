package group.esploro.regulus.identity;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClaimsTest {

    private static Set<String> withNull(String value) {
        return new HashSet<>(Arrays.asList(value, null));
    }

    @Test
    void nullRoleAndPurposeAreNotHeld() {
        Claims empty = new Claims("acme", Jurisdiction.UK, Set.of(), Set.of(), Set.of(), Map.of());
        Claims full = new Claims("acme", Jurisdiction.UK, Set.of("support"), Set.of("ops"), Set.of(), Map.of());

        assertThat(empty.hasRole(null)).isFalse();
        assertThat(empty.hasPurpose(null)).isFalse();
        assertThat(full.hasRole(null)).isFalse();
        assertThat(full.hasPurpose(null)).isFalse();
        assertThat(full.hasRole("ops")).isTrue();
        assertThat(full.hasPurpose("support")).isTrue();
    }

    @Test
    void nullPurposeCodeIsRejectedByName() {
        assertThatThrownBy(() -> new Claims("acme", Jurisdiction.UK, withNull("support"), null, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("Claims.purposeCodes");
    }

    @Test
    void nullRoleIsRejectedByName() {
        assertThatThrownBy(() -> new Claims("acme", Jurisdiction.UK, null, withNull("ops"), null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("Claims.roles");
    }

    @Test
    void nullLawfulBasisIsRejectedByName() {
        assertThatThrownBy(() -> new Claims("acme", Jurisdiction.UK, null, null, withNull("contract"), null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("Claims.lawfulBases");
    }

    @Test
    void nullExtensionKeyOrValueIsRejectedByName() {
        Map<String, String> nullKey = new HashMap<>();
        nullKey.put(null, "ops");
        Map<String, String> nullValue = new HashMap<>();
        nullValue.put("dept", null);

        assertThatThrownBy(() -> new Claims("acme", Jurisdiction.UK, null, null, null, nullKey))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("Claims.extensions");
        assertThatThrownBy(() -> new Claims("acme", Jurisdiction.UK, null, null, null, nullValue))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("Claims.extensions");
    }

    @Test
    void nullCollectionsBecomeEmptyAndStayUnmodifiable() {
        Claims claims = new Claims("acme", Jurisdiction.UK, null, null, null, null);

        assertThat(claims.purposeCodes()).isEmpty();
        assertThat(claims.roles()).isEmpty();
        assertThat(claims.lawfulBases()).isEmpty();
        assertThat(claims.extensions()).isEmpty();
        assertThatThrownBy(() -> claims.roles().add("admin"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void changingTheSetPassedInDoesNotChangeTheClaims() {
        Set<String> roles = new HashSet<>(Set.of("ops"));
        Claims claims = new Claims("acme", Jurisdiction.UK, null, roles, null, null);

        roles.add("admin");

        assertThat(claims.hasRole("admin")).isFalse();
    }

    @Test
    void tenantAndJurisdictionAreStillRequired() {
        assertThatThrownBy(() -> new Claims(null, Jurisdiction.UK, null, null, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("Claims.tenantId");
        assertThatThrownBy(() -> new Claims("acme", null, null, null, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("Claims.jurisdiction");
    }
}
