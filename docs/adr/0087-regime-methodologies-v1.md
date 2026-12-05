# ADR 0087: Regime methodologies v1

- Status: accepted for Slice 2 implementation (owner approval recorded on Issue #157)
- Date: 2026-12-05
- Related: ADR 0016, 0017, 0025, 0048, 0068, 0071, 0079, 0080, 0082, 0086; Issue #157

## Context and boundary

Existing callers calculate regime independently and use different history lengths. The EMA seed
therefore changes with the caller's window. The paper-trading SMA200 gate requires an as-of bar,
while the portfolio backtest accepts an earlier bar. Slice 2 creates reproducible, versioned
snapshots so a later owner-approved slice can switch consumers one at a time.

This slice adds the `com.auratrade.regime` module, V35 storage, the scheduled EOD job, read APIs,
preview-bound history fill, audit events, operations visibility, tests and this ADR/runbook. Existing
strategy, overview, intraday, backtest and paper-trading consumers remain unchanged. There is no UI,
consumer switch, Slice 3 intelligence persistence, or live-order wiring.

## Decisions

### Methodology contract

Methodologies are pure, immutable `id@version` contracts. A reading contains a state, optional
UNKNOWN reason, features, bars used, as-of date, completeness and missing session dates. Confidence
is always null and calibration is `UNCALIBRATED` until a separately approved calibration process
exists. A methodology rejects look-ahead bars.

| Methodology | Input | States | Rule |
|---|---|---|---|
| `nifty-trend@1.0.0` | NIFTY DAY closes; minimum 201, maximum 1,000 expected sessions | BULLISH, SIDEWAYS, BEARISH, UNKNOWN | Delegates to the ADR 0048 `MarketRegimeClassifier`; reports the EMA200 seed weight |
| `nifty-above-sma200@1.0.0` | Exactly 200 expected NIFTY DAY bars, including the as-of session | ABOVE, NOT_ABOVE, UNKNOWN | Paper-trading rule: last close strictly above the 200-bar SMA |

The backtest's at-or-before SMA behavior remains a documented legacy difference. B-054 (intraday
context looks up `NIFTY 50` instead of the stored `NIFTY` symbol and uses a calendar-day offset)
remains for a separate fix; Slice 2 does not modify that caller.

### Provider and calendar

The architecture uses only `MarketDataProvider`; the source key comes from the selected provider
bean's `name()`. UPSTOX is the selected current provider. Source is part of the snapshot key,
canonical hash and response. The module never falls back to another provider or combines sources.
Index prices remain unadjusted, as required by the existing `CandleSeriesReader` contract; the
adjustment policy is still explicit in the snapshot key and hash.

P-2 remains open. The repository calendar covers 2018–2026 and contains no verified 2027 coverage.
No 2027 holiday, special-session or `COVERS,2027` row is invented here. Calendar-dependent
planning for an uncovered year fails visibly, writes no snapshot and is surfaced as
`NOT_COMPUTED` and an operations warning.

### Strict completeness (D5)

`TradingCalendar` defines the expected sessions in each methodology's required input window.
Weekends and listed holidays are excluded; `SPECIAL` sessions are expected. Any missing expected
session yields `UNKNOWN`, its reason and the exact missing dates. There is no tolerance, stale-price
substitution or inferred bar. A missing as-of bar is always UNKNOWN. Fewer than the minimum history
is UNKNOWN. `complete` means the as-of bar exists and no expected session in the evaluated window
is missing; short history may be complete but remains UNKNOWN.

The read-only D5 report assesses `FROM..CUTOFF` from the calendar, not from the stored-bar range.
The default cutoff is the latest SUCCEEDED or PARTIAL `eod-candles` window; `CUTOFF` overrides it.
It distinguishes LEADING, INTERIOR and TRAILING gaps, lists uncovered calendar years and reports
UNASSESSABLE when there is no cutoff or any assessed year is uncovered. Regression scenarios S0–S5
are recorded in the report script and runbook.

### Snapshot identity, order and writes

The key is methodology id/version, index instrument, provider source, adjustment policy, EOD
granularity and session date. `regime_read_seq` orders input reads; `computed_at` and
`max_bar_ingested_at` are diagnostic only. A repeatable-read database snapshot supplies the index
identity, bars, ingestion timestamps and expected sessions. The current view chooses the greatest
`read_seq` for a key, even when that reading is incomplete or UNKNOWN. It never falls back to an
older complete row. Changed logical inputs append a row with `supersedes_id`; an identical current
hash is a no-op. A change A → B → A appends the final A again.

**PostgreSQL implementation note:** PostgreSQL does not permit `nextval()` inside a read-only
transaction. The sequence value is therefore allocated immediately before opening the read-only
REPEATABLE READ transaction. The shared `regime-snapshot` lease serializes all regime writers, so
the allocated values still preserve the order of regime input reads. Snapshot inserts use a later
transaction that renews and checks the same lease before writing; an expired writer is fenced out.
This is the database-compatible form of the accepted `read_seq` watermark design.

### Input hash

`regime-input-v2` is lowercase SHA-256 over canonical UTF-8 lines in fixed order: schema, method
and version, sorted parameters, logical index identity (`segment:symbol`), DAY interval, source,
adjustment policy, ordered expected session dates, as-of date, oldest-first OHLCV bars and missing
dates. Decimal values use `stripTrailingZeros().toPlainString()`. Surrogate database ids, ingestion
time and computation time are excluded. Indexes are not adjusted by the reader, so no adjustment
rows are applied for the current NIFTY input.

### Jobs, history fill and auditing

`regime-snapshot` runs at 20:05 IST after EOD candles and price adjustments, before discovery ranking,
and after startup. It owes only EOD-completed sessions, processes at most five per run and stores
UNKNOWN readings as facts. More than five owed sessions is reported. At 20:30 IST the readiness
check warns if the latest EOD session has no EVALUATED reading for both methodologies. UNKNOWN
readings and uncovered calendar years are surfaced in the JobAlerts log and Operations Center.

History fill is owner-only and bounded to 2,000 sessions. It requires an append-only preview that
records methodology versions, counts, missing dates, a canonical preview hash, owner and 24-hour
expiry. Execution requires that exact preview id/hash and the exact UNKNOWN reading count. The
server revalidates before accepting and again before writing; a stale preview returns
`REGIME_PREVIEW_STALE`, and input drift stops at the first changed session. Earlier correctly
written sessions remain append-only and can be resumed with a new preview. A single database lease
serializes scheduled runs, preview generation and fill execution. Progress is exposed through the
existing execution-job service.

Audit actions are `REGIME_FILL_PREVIEWED`, `REGIME_FILL_STARTED`, `REGIME_FILL_FINISHED` and
`REGIME_FILL_STOPPED`. Both preview and snapshot tables reject UPDATE, DELETE and TRUNCATE.

### API contract

All reads require a signed-in user. Fill previews and execution require OWNER and the normal CSRF
token.

| Endpoint | Behavior |
|---|---|
| `GET /api/v1/regime/methodologies` | Versioned definitions, inputs, states, source and adjustment policy |
| `GET /api/v1/regime/snapshots/current?methodology=&version=&session=[&source=]` | Exact session only; `EVALUATED`, `UNKNOWN`, or `NOT_COMPUTED`; never an older date |
| `GET /api/v1/regime/snapshots?methodology=&version=&from=&to=&limit=&after=[&source=]` | Current rows, ascending by session; keyset cursor, max 250 per page and 2,000 sessions per range |
| `GET /api/v1/regime/snapshots/{id}/revisions` | All append-only reads for the same snapshot key, newest watermark first |
| `POST /api/v1/regime/fills/previews?from=&to=` | Owner-only completeness preview |
| `POST /api/v1/regime/fills` | Owner-only execution against the exact preview |
| `GET /api/v1/regime/fills/{executionId}` | Existing execution-job progress and result |

`UNKNOWN` is a 200 response with its reason and missing dates. `NOT_COMPUTED` is a 200 response
with a reason, including an uncovered calendar year; no older session is returned.

## Migration and compatibility

V35 adds `regime_read_seq`, append-only `regime_snapshot` and `regime_fill_preview` tables, the
current-snapshot view and lookup indexes. It does not rewrite earlier migrations or existing rows.
Rollback is forward-only: disable `auratrade.jobs.regime-snapshot.enabled` (the table is additive
and no consumer depends on it). Existing API behavior, screens, golden strategy outputs and
consumer calculations remain unchanged.

## Owner prerequisites and acceptance

- P-1: the platform remains provider-agnostic; UPSTOX is the current selected provider. A deployed
  environment must configure it explicitly and verify the methodologies endpoint reports
  `candleSource: UPSTOX`.
- P-2: the owner will verify 2027 NSE holiday and special-session rows against the official source,
  then add `COVERS,2027` last and complete the calendar runbook. It remains open until deployed and
  verified; no Slice 2 code claims 2027 coverage.
- D5 remains strict for every methodology input window.
- Integration coverage exercises V35 constraints and append-only enforcement, current read order,
  duplicate no-op, changed-input superseding, lease fencing, preview binding/staleness/drift, API
  authorization, history bounds, EOD catch-up cap and uncovered-year failure.
- `StrategyGoldenTest` remains unchanged and the project's `./mvnw verify` is the final quality gate.
