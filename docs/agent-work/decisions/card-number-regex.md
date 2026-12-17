# Broaden card-number redaction to ISO/IEC 7812-1 lengths

The old pattern only matched 16-digit numbers in four groups of four, so American Express numbers (15 digits, printed 4-6-5) and other valid PAN lengths reached the audit trail unredacted — a PCI DSS gap.

One pattern now covers three shapes: 4-4-4-4, Amex 4-6-5, and plain runs of 13-19 digits. Backreferences (`\1`, `\2`) require the separator style to be consistent within a grouped number, so mixed forms are not silently matched. The mask text stays `[CARD:****-****-****-****]` for all shapes, preserving existing audit-event format.

Alternative considered: adding Luhn validation. Deferred because it is optional in the issue and cannot be expressed in the declarative `PiiPattern` list without changing the filter loop, which would widen the change. The 10-digit negative case is handled by the 13-digit lower bound.
