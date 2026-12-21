-- Events the audit logger rejected before sealing. Holds no event payload:
-- only identifiers, the failed check and a hash of the canonical event JSON.
-- Identifiers are wider than audit_events so overlong values still fit.
CREATE TABLE audit_dead_letters (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id       VARCHAR(256),
    event_type     VARCHAR(50),
    correlation_id VARCHAR(256),
    tenant_id      VARCHAR(64)  NOT NULL DEFAULT 'default',
    occurred_at    TIMESTAMPTZ,
    rejected_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    error_class    VARCHAR(50)  NOT NULL,
    error_message  VARCHAR(500) NOT NULL,
    event_hash     CHAR(64)     NOT NULL
);

CREATE INDEX idx_audit_dead_letters_rejected_at ON audit_dead_letters (rejected_at);
CREATE INDEX idx_audit_dead_letters_correlation_id ON audit_dead_letters (correlation_id);
CREATE INDEX idx_audit_dead_letters_event_id ON audit_dead_letters (event_id);
CREATE INDEX idx_audit_dead_letters_tenant_rejected ON audit_dead_letters (tenant_id, rejected_at);

COMMENT ON TABLE audit_dead_letters IS 'Audit events rejected before sealing, kept for investigation without storing the event payload.';
COMMENT ON COLUMN audit_dead_letters.event_hash IS 'SHA-256 hex of the canonical event JSON; identifies the rejected event without retaining its contents.';
COMMENT ON COLUMN audit_dead_letters.error_class IS 'Class or category of the check that rejected the event.';
COMMENT ON COLUMN audit_dead_letters.error_message IS 'Which check failed, e.g. userAgent has 201 characters, limit is 200.';
