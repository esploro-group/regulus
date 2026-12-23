# Validate required registry fields and omit absent audit details

[Issue #311](https://github.com/esploro-group/regulus/issues/311) · 23 December 2026 · OpenAI Codex

A registration needs a name, version, risk tier and status. Reject missing values before generating an ID or writing to the registry. A deployment needs a record, but its environment and region are optional. A performance alert needs a status but can lack metrics.

Omit absent optional keys from immutable audit details. A placeholder such as "unknown" could be mistaken for a supplied value. Rejecting a deployment solely for a missing region would also change the documented behaviour.

Preparing the details before a write avoids the reported partial updates without introducing rollback logic. The registry and audit history remain separate in-memory collections. This change makes no transactional guarantee for concurrent readers.
