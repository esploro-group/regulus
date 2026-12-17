package group.esploro.regulus.privacy.filter;

/**
 * Luhn (mod 10) check digit validation, as used for payment card numbers
 * (ISO/IEC 7812-1, Annex B).
 */
public final class Luhn {

    private Luhn() {
    }

    /**
     * Returns {@code true} when the digits pass the Luhn check.
     * Spaces and dashes are ignored; any other non-digit character, or an
     * input with fewer than two digits, fails the check.
     *
     * @param digits the number to check, optionally grouped with spaces or dashes
     * @return whether the number passes the Luhn check
     */
    public static boolean isValid(String digits) {
        if (digits == null) {
            return false;
        }
        int sum = 0;
        int count = 0;
        boolean doubleIt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            char c = digits.charAt(i);
            if (c == ' ' || c == '-') {
                continue;
            }
            if (c < '0' || c > '9') {
                return false;
            }
            int d = c - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            count++;
            doubleIt = !doubleIt;
        }
        return count >= 2 && sum % 10 == 0;
    }
}
