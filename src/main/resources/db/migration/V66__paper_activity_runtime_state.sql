-- Last journalled quote-feed or evaluation state for each account session.
CREATE TABLE paper_activity_runtime_state (
  account_id BIGINT NOT NULL REFERENCES paper_account(id) ON DELETE CASCADE,
  session_date DATE NOT NULL,
  kind TEXT NOT NULL CHECK (kind IN ('QUOTE_FEED', 'EVALUATION')),
  state TEXT NOT NULL,
  observed_at TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (account_id, session_date, kind)
);
