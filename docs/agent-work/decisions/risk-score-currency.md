# Reject risk scores without a GBP conversion

A high score would assert a risk band without a measured amount. Both MCP controllers already expose the tool error flag, so the caller can correct its input without interpreting a fabricated score.

Use the rate table for conversion and for the list of supported currencies. For a missing key, Java's currency registry distinguishes an invalid code from a valid code that needs a rate.
