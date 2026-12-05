# Regime snapshots runbook

This runbook covers the Slice 2 `regime-snapshot` job and the owner-only history fill. Snapshots are
reproducible research evidence; no consumer is switched in Slice 2.

## Check the current methodology and provider

1. Sign in and request `GET /api/v1/regime/methodologies`.
2. Confirm the methodology ids and versions, the NIFTY/DAY input windows and `candleSource`.
3. UPSTOX is the current configured provider. A deployment must explicitly configure it; the
   regime module never substitutes a different provider or combines sources.
4. Request `GET /api/v1/regime/snapshots/current` for the exact session. Read `status`:
   - `EVALUATED`: a methodology state was stored;
   - `UNKNOWN`: the reading was computed but cannot be evaluated; inspect `unknownReason` and
     `missingSessions`;
   - `NOT_COMPUTED`: no exact-session row exists, or the session's calendar year is uncovered.

The API never substitutes an older snapshot for a requested session. History uses ascending
session-date keyset pagination with `after`, and exposes prior reads through the revisions endpoint.

## Assess completeness before a history fill

Run `scripts/research/regime-d5-completeness.sh` from the repository root with the local PostgreSQL
service available. It defaults to the latest SUCCEEDED/PARTIAL `eod-candles` run as the authoritative
cutoff; `FROM` and `CUTOFF` may be set explicitly. It is read-only and rolls back its temporary
objects.

The expected range comes from the NSE calendar alone, so missing leading, interior and trailing
sessions remain visible. Check the final verdict:

- `COMPLETE`: all expected sessions in covered years have source-specific bars;
- `INCOMPLETE`: inspect each reported missing date and its LEADING, INTERIOR or TRAILING kind;
- `UNASSESSABLE`: no cutoff exists or the calendar does not cover one or more years. No coverage
  percentage is claimed for an uncovered year.

Revision 5 regression scenarios:

| Scenario | Required result |
|---|---|
| S0 complete history | COMPLETE |
| S1 latest expected session missing | Listed TRAILING; coverage below 100%; the as-of reading is UNKNOWN |
| S2 missing SPECIAL session | Listed as INTERIOR and special; INCOMPLETE |
| S3 cutoff in uncovered 2027 | UNASSESSABLE with 2027 named |
| S4 first three sessions missing | Listed as LEADING; INCOMPLETE |
| S5 no EOD cutoff and no override | UNASSESSABLE: no cutoff |

D5 is strict. Any missing expected session in a methodology's required window produces UNKNOWN
with exact missing dates. Do not accept a percentage, run-length tolerance, stale price or inferred
bar as a replacement.

## Repair and preview

1. Repair only through the existing benchmark-load path using the same configured candle provider.
   A gap that source cannot repair remains UNKNOWN; do not mix providers.
2. As OWNER, create a fill preview with
   `POST /api/v1/regime/fills/previews?from=YYYY-MM-DD&to=YYYY-MM-DD`.
3. Review each methodology's EVALUATED/UNKNOWN counts and missing session dates. The preview expires
   after 24 hours and is bound to the input hash, exact range and methodology versions.
4. Submit `POST /api/v1/regime/fills` with the exact `previewId`, `previewHash` and
   `confirmUnknownSessions` count shown in the preview. There is no unpreviewed fill and no generic
   accept-gaps switch.
5. Follow the returned execution id at `GET /api/v1/regime/fills/{executionId}`. Progress is stored
   in the existing execution-job event stream. An expired lease is recoverable; preview the
   remaining range again before resuming.

The server revalidates the full preview before accepting the request and again before writing. A
stale preview returns `REGIME_PREVIEW_STALE` without writing. If data changes during execution, the
fill stops at the first changed session; already written readings stay append-only and the rest
require a new preview. Repeated identical inputs are a no-op.

## Job health and recovery

`regime-snapshot` runs at 20:05 IST after `price-adjustments`, before `discovery-ranking`, and after
startup. It processes only sessions completed by `eod-candles`, with at most five sessions per run.
Older history is filled through the preview workflow. UNKNOWN readings are stored and raise an
alert; an uncovered calendar year fails visibly, writes no snapshot and appears as NOT_COMPUTED.

The 20:30 IST readiness check warns if the latest completed EOD session is not EVALUATED for both
methodologies. The Job Dashboard and Operations Center show the job, its catch-up window and regime
readiness warning. A missing next-year calendar is an existing CalendarAlerts/Operations warning.

Common cases:

- **Provider/EOD outage:** EOD fails or has no completed window; the regime job owes nothing. The
  exact current session is NOT_COMPUTED. Restore the same provider, then allow catch-up or use a
  preview for older sessions.
- **Data gap:** the report and preview list missing dates. Repair with the same source if available;
  otherwise preserve UNKNOWN and its dates.
- **Late candle correction:** the next coherent read has a higher `read_seq`; it becomes current,
  even if the result is UNKNOWN. Prior rows remain visible as revisions.
- **Calendar correction:** preview and refill the affected range. A changed expected-date list
  changes the input hash. Do not invent holiday or special-session rows.
- **Lease lost or process stopped:** writes from the expired holder are fenced. Re-preview and
  resume the remaining range.

## 2027 calendar prerequisite (P-2)

The repository does not cover 2027. This slice adds no 2027 dates and does not claim that year is
covered. Before any job computes a 2027 session, follow
[`trading-calendar.md`](trading-calendar.md): verify each regular holiday and special session from
the official NSE Equities Trading Holidays page or circular, record its URL and check date, add
`COVERS,2027` only after verified rows, run calendar tests and `./mvnw verify`, and confirm startup
has no 2027 CalendarAlerts warning. The owner target is 25 December 2026; completion remains open
until merged, deployed and verified.

## Disable and rollback

Set `auratrade.jobs.regime-snapshot.enabled=false` to stop scheduled calculation. V35 is additive
and forward-only; no existing consumer depends on its tables. Do not delete or edit snapshot or
preview rows. A future schema removal requires a separate reviewed migration.
