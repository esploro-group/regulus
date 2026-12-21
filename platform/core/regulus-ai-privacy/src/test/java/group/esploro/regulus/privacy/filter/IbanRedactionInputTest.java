package group.esploro.regulus.privacy.filter;

import group.esploro.regulus.privacy.model.RedactionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class IbanRedactionInputTest {

    private final PiiPatternFilter filter = new PiiPatternFilter();

    @ParameterizedTest
    @ValueSource(strings = {
            "BE68 539O 0754 7034", // Letter O copied in place of zero.
            "BE68 5390 0754 7043", // Last two digits transposed.
            "BE6B 5390 0754 7034", // Letter in the check digits.
            "BE68 5390 0754 703",  // Last digit missing.
            "BE68 5390 0754 70?4", // Unreadable digit.
            "BE68 5390 0754 7034_1",
            "refGB82WEST12345698765432"
    })
    void leavesMistypedIbansAndLongerReferencesIntact(String value) {
        String input = "Reference: " + value + ".";

        RedactionResult result = filter.redact(input);

        assertThat(result.redactedContent()).isEqualTo(input);
        assertThat(result.redactedFields()).isEmpty();
    }

    @Test
    void invalidIbanDoesNotPreventEmailRedactionInTheSamePayload() {
        String input = "{\"iban\":\"BE68 5390 0754 7043\",\"email\":\"ops@example.org\"}";

        RedactionResult result = filter.redact(input);

        assertThat(result.redactedContent()).isEqualTo("{\"iban\":\"BE68 5390 0754 7043\",\"email\":\"[EMAIL:redacted]\"}");
        assertThat(result.redactedFields()).extracting(RedactionResult.RedactedField::path).containsExactly("email");
    }

    @Test
    void preservesLineBreaksAndTabsAroundACorrectedIban() {
        String input = "Original:\tBE68 5390 0754 7043\r\nCorrection:\tBE68 5390 0754 7034\r\n";

        RedactionResult result = filter.redact(input);

        assertThat(result.redactedContent()).isEqualTo("Original:\tBE68 5390 0754 7043\r\nCorrection:\t[IBAN:redacted]\r\n");
        assertThat(result.redactedFields()).extracting(RedactionResult.RedactedField::path).containsExactly("iban");
    }
}
