-- Delivery leases are separate from immutable recommendation revisions.
ALTER TABLE recommendation_outbox
  ADD COLUMN delivery_attempts INT NOT NULL DEFAULT 0 CHECK (delivery_attempts >= 0),
  ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
  ADD COLUMN lease_token UUID,
  ADD COLUMN lease_until TIMESTAMPTZ,
  ADD COLUMN delivered_at TIMESTAMPTZ,
  ADD CONSTRAINT recommendation_outbox_lease_pair
    CHECK ((lease_token IS NULL) = (lease_until IS NULL)),
  ADD CONSTRAINT recommendation_outbox_delivered_unleased
    CHECK (delivered_at IS NULL OR lease_token IS NULL);

CREATE INDEX recommendation_outbox_pending
  ON recommendation_outbox (next_attempt_at, id)
  WHERE delivered_at IS NULL;

COMMENT ON COLUMN recommendation_outbox.delivered_at IS
  'Acknowledged by the configured dispatch sink, not by individual desktop clients.';
