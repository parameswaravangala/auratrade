-- OM-27 (PR #243 review). The live view filters identity scope only. V79 also kept just the latest
-- master date per exchange, which hid index and other rows loaded on an older date from readers that
-- never had that date rule. Historical rows carry NULL last_seen_on, so scope alone keeps them out;
-- each reader keeps the date rule it always had. Forward-only: the view has no dependants in V79.
CREATE OR REPLACE VIEW instrument_live AS
SELECT i.*
FROM instrument i
WHERE i.identity_scope = 'LIVE_MASTER';
