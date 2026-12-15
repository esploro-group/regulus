# Tighten NINO prefix to NIM39110 rules

The built-in NINO regex applied one letter set to both prefix positions, so it matched values HMRC says cannot be National Insurance numbers (`GB123456A`, `AO123456B`). That inflates redaction counts in audit events.

Use a negative lookahead for the seven unused prefixes and a separate, narrower set for the second letter that drops O. This keeps the rule as a single compiled `Pattern` and avoids touching the plugin's matching loop.

Alternative considered: a post-match filter in the plugin. Rejected because it would duplicate prefix logic outside the pattern and slow every match. The regex-only change keeps the source of truth in `BuiltInPatterns`, consistent with the other PII patterns.
