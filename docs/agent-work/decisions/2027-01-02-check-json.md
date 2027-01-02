# Encoding check requests (#438)

Build the request with the existing HTTPX client before sending it. This
uses the same JSON encoder, base URL and headers as before. It also lets
the adapter distinguish encoding errors from transport errors without
serialising the payload twice.

A date or a set can raise `TypeError`, and circular structures can raise
`ValueError`. Both return the existing blocking decision with the original
texts. The log identifies the exception class without including the payload.
The handling of responses, audit records and kill-switch operations is unchanged.
