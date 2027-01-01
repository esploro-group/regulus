# Validate completion lengths before conversion

**Decision**: Reject a negative character count at the start of
`TokenCounter.estimate`. Use the same exception type and message format as
`CostCalculator.estimate`.

**Why**: Checking the token count after division would miss lengths from
`-3` to `-1`, because integer division rounds towards zero. Clamping the
length to zero would hide an input error. Zero remains a valid request
for a prompt-only estimate.

[Issue #453](https://github.com/esploro-group/regulus/issues/453)
