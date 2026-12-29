package group.esploro.regulus.privacy.patterns;

/**
 * NHS Number modulus-11 check digit validation (NHS Data Dictionary).
 *
 * <p>An NHS Number is ten digits. The first nine are multiplied by weights 10 down to 2,
 * the products summed, and the check digit derived as {@code 11 - (sum % 11)}: a result of
 * 11 means 0, and a result of 10 means the number is invalid.
 */
public final class NhsNumber {

    private NhsNumber() {
    }

    /**
     * Returns {@code true} when the given text is a ten-digit NHS Number whose check digit
     * passes the modulus-11 rule. Whitespace between digit groups is ignored, matching the
     * {@code \s} separators the detection pattern accepts; any other non-digit character, or a
     * wrong length, fails the check.
     *
     * @param value the candidate NHS Number, optionally grouped with whitespace
     * @return whether the number passes the modulus-11 check
     */
    public static boolean isValid(String value) {
        if (value == null) {
            return false;
        }
        StringBuilder digits = new StringBuilder(10);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c)) {
                continue;
            }
            if (c < '0' || c > '9') {
                return false;
            }
            digits.append(c);
        }
        if (digits.length() != 10) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 9; i++) {
            sum += (digits.charAt(i) - '0') * (10 - i);
        }
        int remainder = sum % 11;
        int check = 11 - remainder;
        if (check == 11) {
            check = 0;
        }
        if (check == 10) {
            return false;
        }
        return check == (digits.charAt(9) - '0');
    }
}
