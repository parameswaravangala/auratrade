CREATE TABLE intelligence_feed_monitor (
  feed_id TEXT PRIMARY KEY,
  enabled BOOLEAN NOT NULL DEFAULT FALSE,
  interval_minutes INTEGER NOT NULL DEFAULT 30 CHECK (interval_minutes BETWEEN 15 AND 1440),
  last_attempt TIMESTAMPTZ,
  last_success TIMESTAMPTZ,
  retry_at TIMESTAMPTZ,
  last_outcome TEXT CHECK (last_outcome IN ('RUNNING', 'OK', 'FAILED', 'RATE_LIMITED')),
  observed_count INTEGER,
  new_count INTEGER,
  lease_token UUID,
  lease_until TIMESTAMPTZ
);

INSERT INTO intelligence_feed_monitor (feed_id) VALUES
  ('RBI'), ('SEBI'), ('PIB'), ('NSE_ANNOUNCEMENTS'), ('NSE_RESULTS'),
  ('NSE_ACTIONS'), ('BSE_ANNOUNCEMENTS');
