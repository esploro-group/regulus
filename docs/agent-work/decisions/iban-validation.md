# Shared IBAN validation

The previous regex accepted incorrect check digits and
rejected valid IBANs longer than 31 characters.

I placed Iban.isValid(String) in regulus-ai-privacy because
both the agents starter and ADK plugins already depend on
this module. This allows #53 to reuse the same validation
logic without introducing another dependency.

Country-specific lengths come from the SWIFT IBAN Registry,
Release 103 (September 2026).

The validator computes the ISO/IEC 7064 MOD 97-10 remainder
incrementally, avoiding the need to construct a large integer.

Country length and check digit range are validated separately,
since a correct remainder alone does not guarantee a valid IBAN.
