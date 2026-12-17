package group.esploro.regulus.adk.plugins;

import java.util.regex.Pattern;

final class BuiltInPatterns {

    private BuiltInPatterns() {}

    static Pattern regex(RegulusPrivacyPlugin.BuiltInPattern p) {
        return switch (p) {
            // HMRC NIM39110: D,F,I,Q,U,V never used; O never used as 2nd letter;
            // excluded prefixes BG,GB,KN,NK,NT,TN,ZZ. Final letter A-D.
            case NINO -> Pattern.compile("\\b(?!BG|GB|KN|NK|NT|TN|ZZ)[A-CEGHJ-PR-TW-Z][A-CEGHJ-NPR-TW-Z](?:\\d{6}| \\d{2} \\d{2} \\d{2} )[A-D]\\b");
            // ISO 13616-1: compact and space-separated paper format, case-insensitive.
            // Groups of four with a final 1-4 group, so a trailing word is not consumed.
            case IBAN              -> Pattern.compile("\\b[A-Z]{2}\\d{2}(?: ?[A-Z0-9]{4}){2,} ?[A-Z0-9]{1,4}\\b", Pattern.CASE_INSENSITIVE);
            case BIC               -> Pattern.compile("\\b[A-Z]{4}[A-Z]{2}[A-Z0-9]{2}([A-Z0-9]{3})?\\b");
            // Sort codes are written 12-34-56, 12 34 56 or 123456. Accept a consistent
            // '-' or single space via a backreference; the bare form is deliberately not
            // matched here (it collides with six-digit dates such as 171226).
            case SORT_CODE         -> Pattern.compile("\\b\\d{2}([- ])\\d{2}\\1\\d{2}\\b");
            case UK_ACCOUNT_NUMBER -> Pattern.compile("\\b\\d{8}\\b");
            // Royal Mail postcodes are written in upper case, but chat messages often use
            // lower or mixed case. Case-insensitive so sw1a 1aa is redacted too.
            case UK_POSTCODE       -> Pattern.compile("\\b[A-Z]{1,2}\\d[A-Z\\d]?\\s*\\d[A-Z]{2}\\b", Pattern.CASE_INSENSITIVE);
            case EMAIL             -> Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
            case NHS_NUMBER        -> Pattern.compile("\\b\\d{3}\\s?\\d{3}\\s?\\d{4}\\b");
        };
    }
}
