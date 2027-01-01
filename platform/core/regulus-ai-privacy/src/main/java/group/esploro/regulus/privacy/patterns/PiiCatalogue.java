package group.esploro.regulus.privacy.patterns;

import group.esploro.regulus.privacy.Bic;
import group.esploro.regulus.privacy.Iban;
import group.esploro.regulus.privacy.UkAccountNumber;
import group.esploro.regulus.privacy.filter.Luhn;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The single catalogue of built-in PII patterns shared by the Spring privacy filter
 * ({@code PiiPatternFilter}) and the ADK privacy plugin ({@code RegulusPrivacyPlugin}).
 *
 * <p>Each entry holds the detection regex, an optional check-digit / shape validator, the
 * mask text used by the filter, and a citation for the format. Where the two components
 * previously disagreed, the stricter rule is used here:
 * <ul>
 *   <li>NINO: HMRC NIM39110 excluded prefixes and letters, case-insensitive, compact or
 *       consistently spaced digits (inconsistent spacing such as {@code AB 12 3456 C} fails).</li>
 *   <li>Sort code: consistent {@code -} or single-space separators; bare six digits are not
 *       matched because they collide with dates.</li>
 *   <li>IBAN: country-specific length and ISO/IEC 7064 MOD 97-10 check digits; paper format
 *       and lower-case input accepted, so ISINs are not mistaken for IBANs.</li>
 *   <li>Postcode: case-insensitive, with or without a space.</li>
 * </ul>
 *
 * <p>The ADK plugin replaces matches with stable tokens ({@code <NAME_n>}) instead of the
 * filter's fixed mask text, but uses the same regex and validator from this catalogue.
 * Components choose which identifiers to enable: the ADK plugin and the LangChain4j guardrails
 * include NHS Number, while the Spring filter's default set does not.
 */
public final class PiiCatalogue {

    /** Identifiers in the catalogue; the names match {@code RegulusPrivacyPlugin.BuiltInPattern}. */
    public enum Identifier {
        IBAN,
        NINO,
        SORT_CODE,
        UK_ACCOUNT_NUMBER,
        CARD_NUMBER,
        NHS_NUMBER,
        UK_PHONE,
        EMAIL,
        UK_POSTCODE,
        DOB_DMY,
        BIC
    }

    /** One built-in PII rule. When {@code validator} is set, a regex match is only redacted if it passes. */
    public record Entry(
        Identifier id,
        String name,
        String fieldType,
        Pattern pattern,
        Predicate<String> validator,
        String mask,
        String source
    ) {
        public boolean accepts(String match) {
            return validator == null || validator.test(match);
        }
    }

    /** All built-in entries, in filter order. IBAN comes first so its digits are not mistaken
     * for a card or account number. */
    public static final List<Entry> ALL = List.of(
        // ISO 13616-1 / ISO/IEC 7064 MOD 97-10; country-specific lengths, paper format allowed.
        new Entry(
            Identifier.IBAN, "iban", "BANK_ACCOUNT", Iban.CANDIDATE, Iban::isValid,
            "[IBAN:redacted]", "ISO 13616-1; ISO/IEC 7064 MOD 97-10 (Swift IBAN Registry)"),

        // HMRC NIM39110: D,F,I,Q,U,V never used; O never used as 2nd letter;
        // excluded prefixes BG,GB,KN,NK,NT,TN,ZZ. Final letter A-D. The backreference
        // keeps digit-group spacing consistent (compact or single spaces).
        new Entry(
            Identifier.NINO, "uk-nino", "NATIONAL_ID",
            Pattern.compile("\\b(?!BG|GB|KN|NK|NT|TN|ZZ)[A-CEGHJ-PR-TW-Z][A-CEGHJ-NPR-TW-Z](?:\\d{6}|(\\s)\\d{2}\\1\\d{2}\\1\\d{2}\\1)[A-D]\\b", Pattern.CASE_INSENSITIVE),
            null, "[NINO:redacted]", "HMRC National Insurance Manual NIM39110"),

        // Sort codes are written 12-34-56, 12 34 56 or 123456. Accept a consistent
        // '-' or single space via a backreference; the bare form is deliberately not
        // matched here (it collides with six-digit dates such as 171226).
        new Entry(
            Identifier.SORT_CODE, "uk-sort-code", "BANK_IDENTIFIER",
            Pattern.compile("\\b\\d{2}([- ])\\d{2}\\1\\d{2}\\b"),
            null, "[SORT:**-**-**]", "UK sort code (Bankers' Clearing House convention)"),

        // UK bank account number: eight digits; compact calendar dates are rejected by the validator.
        new Entry(
            Identifier.UK_ACCOUNT_NUMBER, "uk-account-number", "BANK_ACCOUNT",
            Pattern.compile("\\b\\d{8}\\b"), UkAccountNumber::isValid,
            "[ACCT:********]", "UK bank account number convention"),

        // Payment card numbers (ISO/IEC 7812-1): 4-4-4-4 (16 digits),
        // Amex 4-6-5 (15 digits), plain 13-19 digit runs, and 13-19 single digits, which is
        // how a number read out digit by digit can be transcribed.
        // Backreferences keep separators consistent within a number.
        // Single digits match only as a whole run (no further single digit on either side) that does
        // not start with 0, so a phone number dialled with 00 is not taken for a card.
        // Only matches that pass the Luhn check are redacted, which leaves most timestamps,
        // phone numbers and long references alone; about one in ten passes by chance.
        new Entry(
            Identifier.CARD_NUMBER, "card-number", "PAYMENT_CARD",
            Pattern.compile("\\b(?:\\d{4}([- ]?)\\d{4}\\1\\d{4}\\1\\d{4}|\\d{4}([- ]?)\\d{6}\\2\\d{5}|\\d{13,19}"
                + "|(?<!\\b\\d[- ])[1-9]([- ])\\d(?:\\3\\d){11,17}(?![- ]\\d\\b))\\b"),
            Luhn::isValid, "[CARD:****-****-****-****]", "ISO/IEC 7812-1 Annex B (Luhn)"),

        // NHS Number (NHS Data Dictionary): modulus-11 check digit verified by NhsNumber.
        new Entry(
            Identifier.NHS_NUMBER, "nhs-number", "NATIONAL_ID",
            Pattern.compile("\\b\\d{3}\\s?\\d{3}\\s?\\d{4}\\b"), NhsNumber::isValid,
            "[NHS_NUMBER:redacted]", "NHS Data Dictionary (modulus-11)"),

        new Entry(
            Identifier.UK_PHONE, "uk-phone", "PHONE",
            Pattern.compile("\\b(?:(?:\\+44\\s?|0)(?:7\\d{3}|\\d{4}))\\s?\\d{3}\\s?\\d{3}\\b"),
            null, "[PHONE:redacted]", "UK telephone numbering plan"),

        new Entry(
            Identifier.EMAIL, "email", "EMAIL",
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"),
            null, "[EMAIL:redacted]", "RFC 5322 (address shape, simplified)"),

        // Royal Mail postcodes are usually upper case, but chat messages often use
        // lower or mixed case, so matching is case-insensitive.
        new Entry(
            Identifier.UK_POSTCODE, "uk-postcode", "ADDRESS",
            Pattern.compile("\\b[A-Z]{1,2}\\d[A-Z\\d]?\\s*\\d[A-Z]{2}\\b", Pattern.CASE_INSENSITIVE),
            null, "[POST:redacted]", "Royal Mail postcode format"),

        new Entry(
            Identifier.DOB_DMY, "dob-dmy", "DATE_OF_BIRTH",
            Pattern.compile("\\b(?:0?[1-9]|[12]\\d|3[01])[/-](?:0?[1-9]|1[0-2])[/-](?:19|20)\\d{2}\\b"),
            null, "[DOB:**/**/****]", "Common DD/MM/YYYY date of birth"),

        // ISO 9362: 4 letters + 2 letters + 2 alphanumerics, optional 3-letter branch.
        // Bic::isValid checks characters 5-6 against ISO 3166-1 alpha-2 (+ XK).
        new Entry(
            Identifier.BIC, "bic-swift", "BANK_IDENTIFIER",
            Pattern.compile("\\b[A-Z]{4}[A-Z]{2}[A-Z0-9]{2}(?:[A-Z0-9]{3})?\\b"),
            Bic::isValid, "[BIC:redacted]", "ISO 9362; ISO 3166-1 alpha-2 country code")
    );

    private static final Map<Identifier, Entry> BY_ID = byId();

    private PiiCatalogue() {
    }

    /** The entries the Spring privacy filter enables by default. NHS Number is opt-in there. */
    public static List<Entry> filterDefaults() {
        return ALL.stream().filter(entry -> entry.id() != Identifier.NHS_NUMBER).toList();
    }

    public static Entry of(Identifier id) {
        return BY_ID.get(id);
    }

    public static Pattern pattern(Identifier id) {
        return of(id).pattern();
    }

    public static Predicate<String> validator(Identifier id) {
        return of(id).validator();
    }

    private static Map<Identifier, Entry> byId() {
        Map<Identifier, Entry> map = new HashMap<>();
        for (Entry entry : ALL) {
            map.put(entry.id(), entry);
        }
        return Map.copyOf(map);
    }
}
