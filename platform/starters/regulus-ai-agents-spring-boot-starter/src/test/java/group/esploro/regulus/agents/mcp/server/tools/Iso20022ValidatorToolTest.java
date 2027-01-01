package group.esploro.regulus.agents.mcp.server.tools;

import group.esploro.regulus.agents.mcp.server.McpServer.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class Iso20022ValidatorToolTest {

    private final Iso20022ValidatorTool tool =
            new Iso20022ValidatorTool();

    private ToolResult validate(Object strictMode) {
        return tool.handle(Map.of(
                "message", "<Document/>",
                "messageType", "pacs.008",
                "strictMode", strictMode
        ));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void acceptsBooleanStrictMode(boolean strictMode) {
        ToolResult result = validate(strictMode);

        assertThat(result.isError()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void acceptsStringStrictMode(boolean strictMode) {
        ToolResult expected = validate(strictMode);
        ToolResult actual = validate(String.valueOf(strictMode));

        assertThat(actual).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "no", "invalid", "1"})
    void rejectsInvalidStrictMode(String strictMode) {
        ToolResult result = validate(strictMode);

        assertThat(result.isError()).isTrue();
        assertThat(result.content().getFirst().data().toString())
                .contains("strictMode", "boolean");
    }

    @Test
    void defaultsToFalseWhenStrictModeIsMissing() {
        ToolResult result = tool.handle(Map.of(
                "message", "<Document/>",
                "messageType", "pacs.008"
        ));

        assertThat(result).isEqualTo(validate(false));
    }

    @Test
    void defaultsToFalseWhenStrictModeIsNull() {
        Map<String, Object> arguments = new HashMap<>(Map.of(
                "message", "<Document/>",
                "messageType", "pacs.008"
        ));
        arguments.put("strictMode", null);

        ToolResult result = tool.handle(arguments);

        assertThat(result).isEqualTo(validate(false));
    }

    @ParameterizedTest
    @CsvSource({
            "message, Message is required",
            "messageType, Message type is required"
    })
    void rejectsNullRequiredArgumentLikeMissingArgument(String name, String error) {
        Map<String, Object> arguments = new HashMap<>(Map.of(
                "message", "<Document/>",
                "messageType", "pacs.008"
        ));
        arguments.remove(name);
        ToolResult missing = tool.handle(arguments);
        arguments.put(name, null);

        ToolResult explicitNull = tool.handle(arguments);

        assertThat(missing).isEqualTo(ToolResult.error(error));
        assertThat(explicitNull).isEqualTo(missing);
    }

    @Test
    void recognisesUpperCasePain001UnderTurkishDefaultLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            ToolResult result = tool.handle(Map.of(
                    "message", """
                    <Document><CstmrCdtTrfInitn>
                        <GrpHdr></GrpHdr>
                        <PmtInf><CdtTrfTxInf></CdtTrfTxInf></PmtInf>
                    </CstmrCdtTrfInitn></Document>
                    """,
                    "messageType", "PAIN.001"
            ));

            assertThat(result.isError()).isFalse();
            var validation = (Map<?, ?>) result.content().getFirst().data();
            assertThat(validation.get("valid")).isEqualTo(true);
            assertThat(hasIssue(validation, "UNSUPPORTED_TYPE")).isFalse();
        } finally {
            Locale.setDefault(original);
        }
    }

    private ToolResult validateIban(String iban) {
        String message = """
        <CstmrCdtTrfInitn>
            <GrpHdr></GrpHdr>
            <PmtInf>
                <CdtTrfTxInf>
                    <CdtrAcct>
                        <Id>
                            <IBAN>%s</IBAN>
                        </Id>
                    </CdtrAcct>
                </CdtTrfTxInf>
            </PmtInf>
        </CstmrCdtTrfInitn>
        """.formatted(iban);

        return tool.handle(Map.of(
                "message", message,
                "messageType", "pain.001"
        ));
    }

    // ISO 13616-1 and ISO/IEC 7064 MOD 97-10.
// Country lengths and examples from SWIFT IBAN Registry,
// Release 103, September 2026.
    @ParameterizedTest
    @CsvSource({
            "GB82WEST12345698765432, true",
            "GB83WEST12345698765432, false",
            "GB82WEST12345698765431, false",
            "LC55HEMM000100010012001200023015, true",
            "RU0204452560040702810412345678901, true",
            "RU0304452522540817810538091310419, true",
            "GB82 WEST 1234 5698 7654 32, true",
            "gb82west12345698765432, true"
    })
    void validatesIban(String iban, boolean expectedValid) {
        ToolResult result = validateIban(iban);

        assertThat(result.isError()).isFalse();

        var validation = (Map<?, ?>) result.content().getFirst().data();

        assertThat(validation.get("valid")).isEqualTo(expectedValid);
    }

    @Test
    void rejectsValidChecksumWithWrongCountryLength() {
        // Passes MOD 97 but has 21 characters. GB requires 22.
        ToolResult result = validateIban("GB88WEST1234569876543");

        assertThat(result.isError()).isFalse();

        var validation = (Map<?, ?>) result.content().getFirst().data();

        assertThat(validation.get("valid")).isEqualTo(false);
    }

    @Test
    void rejectsEmptyIban() {
        ToolResult result = validateIban("");

        assertThat(result.isError()).isFalse();

        var validation = (Map<?, ?>) result.content().getFirst().data();

        assertThat(validation.get("valid")).isEqualTo(false);
        assertThat(hasIssue(validation, "INVALID_IBAN")).isTrue();
        assertThat(((Map<?, ?>) validation.get("metadata")).get("ibansFound")).isEqualTo(1);
    }

    private Map<?, ?> validateBicMessage(String messageType, String element, String bic) {
        String message = """
        <Document><FIToFICstmrCdtTrf>
          <GrpHdr><MsgId>1</MsgId></GrpHdr>
          <CdtTrfTxInf><DbtrAgt><FinInstnId><%1$s>%2$s</%1$s></FinInstnId></DbtrAgt></CdtTrfTxInf>
        </FIToFICstmrCdtTrf></Document>
        """.formatted(element, bic);

        ToolResult result = tool.handle(Map.of(
                "message", message,
                "messageType", messageType
        ));

        assertThat(result.isError()).isFalse();
        return (Map<?, ?>) result.content().getFirst().data();
    }

    private static boolean hasIssue(Map<?, ?> validation, String code) {
        return ((java.util.List<?>) validation.get("issues")).stream()
                .anyMatch(issue -> issue.toString().contains(code));
    }

    @Test
    void rejectsMalformedBicfi() {
        var validation = validateBicMessage("pacs.008", "BICFI", "not-a-bic");

        assertThat(validation.get("valid")).isEqualTo(false);
        assertThat(hasIssue(validation, "INVALID_BIC")).isTrue();
        assertThat(((Map<?, ?>) validation.get("metadata")).get("bicsFound")).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BIC", "BICFI"})
    void rejectsEmptyBic(String element) {
        var validation = validateBicMessage("pacs.008", element, "");

        assertThat(validation.get("valid")).isEqualTo(false);
        assertThat(hasIssue(validation, "INVALID_BIC")).isTrue();
        assertThat(((Map<?, ?>) validation.get("metadata")).get("bicsFound")).isEqualTo(1);
    }

    @Test
    void countsWellFormedBicfi() {
        var validation = validateBicMessage("pacs.008", "BICFI", "DEUTDEFF");

        assertThat(hasIssue(validation, "INVALID_BIC")).isFalse();
        assertThat(((Map<?, ?>) validation.get("metadata")).get("bicsFound")).isEqualTo(1);
    }

    @Test
    void stillChecksLegacyBicElement() {
        var invalid = validateBicMessage("pacs.008", "BIC", "not-a-bic");
        assertThat(invalid.get("valid")).isEqualTo(false);
        assertThat(hasIssue(invalid, "INVALID_BIC")).isTrue();

        var valid = validateBicMessage("pacs.008", "BIC", "DEUTDEFF");
        assertThat(hasIssue(valid, "INVALID_BIC")).isFalse();
        assertThat(((Map<?, ?>) valid.get("metadata")).get("bicsFound")).isEqualTo(1);
    }
}
