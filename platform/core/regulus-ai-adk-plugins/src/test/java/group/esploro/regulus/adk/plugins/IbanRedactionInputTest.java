package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class IbanRedactionInputTest {

    private final Redactor redactor = RegulusPlugins.defaultPrivacy().redactor();

    @ParameterizedTest
    @ValueSource(strings = {
            "ZZ02WEST12345698000078", // Valid checksum, unregistered country.
            "BE68 539O 0754 7034",    // Letter O copied in place of zero.
            "BE68 5390 0754 7043",    // Last two digits transposed.
            "order_BE68539007547034",
            "BE68539007547034_backup"
    })
    void rejectedInputDoesNotConsumeATokenOrChangeAuditCounts(String input) {
        Redactor.Scope scope = redactor.newScope();

        RedactionResult rejected = scope.redact(input);

        assertThat(rejected.text()).isEqualTo(input);
        assertThat(rejected.counts()).isEmpty();
        assertThat(scope.counts()).isEmpty();
        assertThat(scope.redact("BE68 5390 0754 7034").text()).isEqualTo("<IBAN_1>");
        assertThat(scope.counts()).isEqualTo(Map.of("IBAN", 1));
    }

    @Test
    void reusesTokensAcrossMessagesAfterAnInvalidCorrection() {
        Redactor.Scope scope = redactor.newScope();
        assertThat(scope.redact("BE68 5390 0754 7034").text()).isEqualTo("<IBAN_1>");

        RedactionResult result = scope.redact("BE68 5390 0754 7043? Use BE68 5390 0754 7034 NO93 8601 1117 947.");

        assertThat(result.text()).isEqualTo("BE68 5390 0754 7043? Use <IBAN_1> <IBAN_2>.");
        assertThat(result.counts()).isEqualTo(Map.of("IBAN", 2));
        assertThat(scope.counts()).isEqualTo(Map.of("IBAN", 3));
    }
}
