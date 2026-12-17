# Match the IBAN paper format in both patterns

IBANs are commonly pasted in the ISO 13616-1 paper format (`GB82 WEST 1234 5698 7654 32`). Neither Regulus pattern matched it, so those values reached the model and audit trail unredacted. The built-in pattern was also case-sensitive.

Both patterns now use one shape: two letters, two digits, two or more full four-character groups, and a final one-to-four-character group, with an optional single space before each group and `CASE_INSENSITIVE`. The `2+` full groups plus short final group encode real IBAN grouping (multiples of four plus a remainder), which lets the match stop before a following English word such as `end`.

Alternative considered: allowing `1-4` characters in every group. Rejected because a plain `end` then matches as a group and gets swallowed, as a quick test confirmed. The stricter grouping avoids that without needing country-length tables.
