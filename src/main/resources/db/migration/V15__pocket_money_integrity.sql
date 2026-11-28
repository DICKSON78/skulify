-- Card UIDs and device keys are stored only as SHA-256 hashes. The display
-- label is masked and derived from that hash; it never contains the full UID.
UPDATE pm_cards
SET uid_label = 'CARD-****' || upper(right(uid_hash, 4))
WHERE uid_label IS NOT NULL;
COMMENT ON COLUMN pm_cards.uid_label IS
    'Masked display label derived from uid_hash; never stores the full card UID';

-- Corrections are new, balanced ledger postings that point at the immutable
-- entry they reverse. The original row is never updated or deleted.
ALTER TABLE pm_ledger_entries ADD COLUMN reversal_of UUID REFERENCES pm_ledger_entries (id);
CREATE INDEX pm_ledger_reversal_idx ON pm_ledger_entries (tenant_id, reversal_of)
    WHERE reversal_of IS NOT NULL;

-- Provider callbacks are stored immutably with their response so a replay with
-- the same key (or the same provider event id) returns the original result.
CREATE TABLE pm_webhook_events (
    id               UUID PRIMARY KEY,
    tenant_id        UUID        NOT NULL REFERENCES tenants (id),
    provider         VARCHAR(40) NOT NULL,
    event_id         VARCHAR(120) NOT NULL,
    payload_hash     VARCHAR(64) NOT NULL,
    response_json    TEXT        NOT NULL,
    idempotency_key  VARCHAR(120) NOT NULL REFERENCES pm_idempotency_keys (idempotency_key),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pm_webhook_event_key UNIQUE (tenant_id, provider, event_id)
);
CREATE INDEX pm_webhook_tenant_idx ON pm_webhook_events (tenant_id, created_at);
CREATE TRIGGER pm_webhook_events_no_update_delete
    BEFORE UPDATE OR DELETE ON pm_webhook_events
    FOR EACH ROW EXECUTE FUNCTION pm_reject_mutation();
CREATE TRIGGER pm_webhook_events_no_truncate
    BEFORE TRUNCATE ON pm_webhook_events
    FOR EACH STATEMENT EXECUTE FUNCTION pm_reject_mutation();
REVOKE UPDATE, DELETE, TRUNCATE ON pm_webhook_events FROM PUBLIC;
