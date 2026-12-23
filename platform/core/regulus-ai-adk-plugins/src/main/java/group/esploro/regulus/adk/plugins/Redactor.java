package group.esploro.regulus.adk.plugins;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;

/**
 * Replaces PII matches with stable tokens such as {@code <NINO_1>}. All patterns are matched
 * against the original text first, and overlapping matches are resolved (earliest start, then
 * longest, then pattern order), so one pattern never matches inside another's token.
 *
 * <p>Within one {@link Scope} the same value always gets the same token, so a NINO that appears in
 * three messages of a conversation becomes {@code <NINO_1>} each time. The originals are not kept.
 */
public final class Redactor {

    private final List<RegulusPrivacyPlugin.NamedPattern> patterns;

    public Redactor(List<RegulusPrivacyPlugin.NamedPattern> patterns) {
        this.patterns = List.copyOf(patterns);
    }

    /** Redacts one piece of text with its own token numbering. */
    public RedactionResult redact(String text) {
        return newScope().redact(text);
    }

    /** A numbering scope; use one per model request or response. */
    public Scope newScope() {
        return new Scope();
    }

    public final class Scope {
        private final Map<String, Map<String, Integer>> tokens = new HashMap<>();
        private final Map<String, Integer> counts = new TreeMap<>();

        private Scope() {}

        public RedactionResult redact(String text) {
            if (text == null || text.isEmpty() || patterns.isEmpty()) {
                return new RedactionResult(text, Map.of());
            }
            List<Match> matches = new ArrayList<>();
            for (int i = 0; i < patterns.size(); i++) {
                RegulusPrivacyPlugin.NamedPattern named = patterns.get(i);
                Matcher m = named.pattern().matcher(text);
                int from = 0;
                while (findNext(m, text, from)) {
                    from = m.end();
                    if (!named.accepts(m.group())) {
                        continue;
                    }
                    if (m.end() > m.start()) {
                        matches.add(new Match(m.start(), m.end(), i));
                    }
                }
            }
            if (matches.isEmpty()) {
                return new RedactionResult(text, Map.of());
            }
            matches.sort(Comparator.comparingInt(Match::start)
                    .thenComparing(Comparator.comparingInt(Match::length).reversed())
                    .thenComparingInt(Match::pattern));

            Map<String, Integer> local = new LinkedHashMap<>();
            StringBuilder out = new StringBuilder(text.length());
            int cursor = 0;
            for (Match match : matches) {
                if (match.start() < cursor) continue; // overlaps a match already replaced
                String name = patterns.get(match.pattern()).name();
                String value = text.substring(match.start(), match.end());
                Map<String, Integer> byValue = tokens.computeIfAbsent(name, k -> new HashMap<>());
                Integer n = byValue.get(value);
                if (n == null) {
                    n = byValue.size() + 1;
                    byValue.put(value, n);
                }
                out.append(text, cursor, match.start()).append('<').append(name).append('_').append(n).append('>');
                cursor = match.end();
                local.merge(name, 1, Integer::sum);
                counts.merge(name, 1, Integer::sum);
            }
            out.append(text, cursor, text.length());
            return new RedactionResult(out.toString(), local);
        }

        /** Matches replaced in this scope so far, by pattern name. */
        public Map<String, Integer> counts() {
            return Map.copyOf(counts);
        }
    }

    private static boolean findNext(Matcher matcher, String text, int from) {
        if (matcher.pattern() != BuiltInPatterns.EMAIL) {
            return matcher.find();
        }
        // An address needs an @ and cannot cross whitespace or the previous match.
        // Leave the actual match (including malformed and adjacent addresses) to the regex.
        int start = text.indexOf('@', from);
        if (start < 0) {
            return false;
        }
        while (start > from && !Character.isWhitespace(text.charAt(start - 1))) {
            start--;
        }
        return matcher.find(start);
    }

    private record Match(int start, int end, int pattern) {
        int length() { return end - start; }
    }
}
