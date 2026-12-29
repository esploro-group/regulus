package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.privacy.patterns.PiiCatalogue;

import java.util.regex.Pattern;

final class BuiltInPatterns {

    static final Pattern EMAIL = PiiCatalogue.pattern(PiiCatalogue.Identifier.EMAIL);

    private BuiltInPatterns() {}

    static Pattern regex(RegulusPrivacyPlugin.BuiltInPattern p) {
        return PiiCatalogue.pattern(PiiCatalogue.Identifier.valueOf(p.name()));
    }
}
