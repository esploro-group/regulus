# Haystack tool confirmation strategy

**Decision**: use the existing asynchronous `RegulusClient.check("tool", ...)` as the
single source of policy decisions, returning a Haystack `ToolExecutionDecision`.
Allow only an explicit allow; every other result or failed check denies the tool.

**Why**: the strategy must not duplicate policy logic or treat an unavailable
control plane as an approval. The Haystack confirmation hook operates before
execution, so the original call ID and arguments can be retained on approval
and a refusal reason returned on denial.

For synchronous Agents, keep a single `asyncio.Runner` with a dedicated client
and close both in the strategy context manager. Running a new event loop for
every call could strand pooled HTTPX connections on closed loops. For async
Agents, await the check on the caller's loop and let the caller close its client.

**Alternatives**: calling `asyncio.run()` for each sync tool call was rejected
because the reused async client may retain connections on a closed loop;
implementing another HTTP client would duplicate check logic. Serialising
the client is not required and could expose credentials; construct it at runtime.

**Boundary**: the hook sees model-provided arguments; values injected later
from Haystack state are outside its scope. This is a tool gate, not an
implementation of model or run lifecycle controls.

**References**: [Regulus #439](https://github.com/esploro-group/regulus/issues/439),
[Haystack hooks API](https://docs.haystack.deepset.ai/reference/hooks-api),
[Haystack human-in-the-loop](https://docs.haystack.deepset.ai/docs/human-in-the-loop).
