package group.esploro.regulus.privacy;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.regex.Pattern;

/**
 * Cheap validation for UK account numbers to cut a common false positive.
 *
 * <p>A UK account number has no public check digit (validation needs the bank's own modulus
 * tables), so a real one cannot be confirmed here. What can be rejected cheaply is a compact
 * calendar date in {@code yyyyMMdd} form with a year in 1900–2099, which occurs often in agent
 * conversations ("statement dated 20261214") and would otherwise be redacted as an account
 * number.
 */
public final class UkAccountNumber {

    private static final Pattern POSSIBLE_DATE = Pattern.compile("(?:19|20)\\d{6}");

    /**
     * {@code uuuu} (proleptic year) rather than {@code yyyy} (year-of-era) is required:
     * with {@link ResolverStyle#STRICT}, a year-of-era cannot be resolved without an era, so
     * {@code yyyyMMdd} would reject every input. STRICT also ensures {@code 20260230} is not a
     * date and therefore still counts as a possible account number.
     */
    private static final DateTimeFormatter DATE = DateTimeFormatter
            .ofPattern("uuuuMMdd").withResolverStyle(ResolverStyle.STRICT);

    private UkAccountNumber() {
    }

    /**
     * Returns {@code false} when the eight digits are a real calendar date in 1900–2099;
     * otherwise {@code true} (so a non-date eight-digit value stays eligible for redaction).
     *
     * @param value the candidate account number
     * @return whether the value is not a compact date in the excluded range
     */
    public static boolean isValid(String value) {
        if (value == null || !POSSIBLE_DATE.matcher(value).matches()) {
            return true;
        }
        try {
            LocalDate.parse(value, DATE);
            return false;
        } catch (DateTimeParseException e) {
            return true; // not a real date, e.g. 20260230
        }
    }
}
