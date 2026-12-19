-- Durable hash chain and provenance scope on audit_events, plus append-only enforcement.

ALTER TABLE audit_events
    ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    ADD COLUMN jurisdiction VARCHAR(64),
    ADD COLUMN chain_id VARCHAR(128),
    ADD COLUMN chain_index BIGINT,
    ADD COLUMN prev_hash VARCHAR(64),
    ADD COLUMN event_hash VARCHAR(64),
    ADD COLUMN signature TEXT,
    ADD COLUMN key_id VARCHAR(128),
    ADD COLUMN event_json TEXT;

-- A chain position is unique per chain. Sealed rows carry the full set of chain
-- columns; unsealed rows (integrity disabled) carry none of them.
ALTER TABLE audit_events
    ADD CONSTRAINT uq_audit_events_chain_position UNIQUE (chain_id, chain_index),
    ADD CONSTRAINT chk_audit_events_chain_complete CHECK (
        (chain_id IS NULL AND chain_index IS NULL AND prev_hash IS NULL
            AND event_hash IS NULL AND event_json IS NULL)
        OR (chain_id IS NOT NULL AND chain_index IS NOT NULL AND prev_hash IS NOT NULL
            AND event_hash IS NOT NULL AND event_json IS NOT NULL AND chain_index >= 0)
    );

CREATE INDEX idx_audit_tenant_id ON audit_events(tenant_id);
CREATE INDEX idx_audit_jurisdiction ON audit_events(jurisdiction);

-- audit_events is append-only: the hash chain only means something while stored
-- rows cannot be changed or removed in place.
CREATE OR REPLACE FUNCTION regulus_audit_events_reject_mutation()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only: % is not permitted', TG_OP
        USING ERRCODE = '55000';
END;
$$;

CREATE TRIGGER audit_events_append_only
BEFORE UPDATE OR DELETE ON audit_events
FOR EACH STATEMENT
EXECUTE FUNCTION regulus_audit_events_reject_mutation();

COMMENT ON COLUMN audit_events.chain_id IS 'Writer chain id; events with different chain ids form independent hash chains.';
COMMENT ON COLUMN audit_events.chain_index IS 'Zero-based position of the event in its chain.';
COMMENT ON COLUMN audit_events.prev_hash IS 'event_hash of the previous event in the chain (64 zeros for index 0).';
COMMENT ON COLUMN audit_events.event_hash IS 'SHA-256 of prev_hash | canonical JSON of the event.';
COMMENT ON COLUMN audit_events.event_json IS 'Canonical JSON of the event that was hashed; the verifier recomputes the hash from it.';
