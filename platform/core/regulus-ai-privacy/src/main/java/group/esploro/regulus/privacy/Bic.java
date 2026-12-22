package group.esploro.regulus.privacy;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Cheap validation for Bank Identifier Codes (ISO 9362) to cut false positives.
 *
 * <p>Characters 5–6 of a BIC are the ISO 3166-1 alpha-2 country code. Checking them against the
 * JDK's list of country codes rejects ordinary uppercase words such as {@code PASSWORD} (WO) or
 * {@code TRANSFER} (SF) that otherwise match the BIC regex. This is not a BIC directory lookup:
 * a word whose 5th–6th letters happen to be a country code (e.g. {@code CUSTOMER}, OM) still
 * passes.
 */
public final class Bic {

    /** Kosovo: used by banks, but absent from the JDK's ISO country list. */
    private static final String KOSOVO = "XK";

    /** Built once: the ISO 3166-1 alpha-2 country codes plus {@code XK}. */
    private static final Set<String> COUNTRY_CODES = countryCodes();

    private Bic() {
    }

    private static Set<String> countryCodes() {
        Set<String> codes = new HashSet<>(Arrays.asList(Locale.getISOCountries()));
        codes.add(KOSOVO);
        return Collections.unmodifiableSet(codes);
    }

    /**
     * Returns {@code true} when the candidate is an 8- or 11-character BIC whose country code
     * (characters 5–6) is a recognised ISO 3166-1 alpha-2 code, or {@code XK}.
     *
     * @param value the candidate BIC
     * @return whether the country code is recognised
     */
    public static boolean isValid(String value) {
        if (value == null || (value.length() != 8 && value.length() != 11)) {
            return false;
        }
        String country = value.substring(4, 6).toUpperCase(Locale.ROOT);
        return COUNTRY_CODES.contains(country);
    }
}
