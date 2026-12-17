package group.esploro.regulus.privacy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class IbanTest {

    // ISO 13616-1 and ISO/IEC 7064 MOD 97-10.
    // Country lengths from SWIFT IBAN Registry, Release 103.
    @ParameterizedTest
    @ValueSource(strings = {
            "GB82 WEST 1234 5698 7654 32",
            "gb82west12345698765432",
            "DE89370400440532013000",
            "BE68 5390 0754 7034",
            "LC55HEMM000100010012001200023015",
            "RU0304452522540817810538091310419",
            "GB97WEST12345698000026",
            "GB98WEST12345698000008"
    })
    void acceptsValidIban(String iban) {
        assertThat(Iban.isValid(iban)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   ",
            "GB83WEST12345698765432",
            "GB82WEST12345698765431",
            "GB88WEST1234569876543", // Valid checksum, wrong GB length.
            "GB82WEST1234569876543!",
            "GB82WEST1234569876543\uFF12", // Non-ASCII digit.
            "ZZ02WEST12345698000078", // Unregistered country code.
            "GB00WEST12345698000026", // Invalid check digits.
            "GB01WEST12345698000008",
            "RU9904452560040702810412345678901"
    })
    void rejectsInvalidIban(String iban) {
        assertThat(Iban.isValid(iban)).isFalse();
    }
}