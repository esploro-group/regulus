# Check request encoding (#438)

The three regression cases failed before the change. The client now blocks
each one before the mock transport is called. All 246 client tests passed
on Python 3.12.

[Session and test results](../sessions/2027-01-02-0148-codex.md)
