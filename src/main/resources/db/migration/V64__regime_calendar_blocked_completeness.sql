-- A missing historical calendar year is distinct from missing known-session candles.
-- Preserve the normal completeness rule; explicitly calendar-blocked readings must be UNKNOWN
-- and incomplete even when all dates in the verified part of the window have candles.
ALTER TABLE regime_snapshot DROP CONSTRAINT regime_snapshot_complete_chk;
ALTER TABLE regime_snapshot ADD CONSTRAINT regime_snapshot_complete_chk CHECK (
  CASE WHEN features ? 'missingCalendarYear'
    THEN state = 'UNKNOWN' AND NOT complete
         AND jsonb_typeof(features->'missingCalendarYear') = 'number'
    ELSE complete = (cardinality(missing_sessions) = 0 AND data_as_of = session_date)
  END
);
