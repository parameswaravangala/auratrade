# OM-27: historical identity design for the 942 quarantined ISINs (aggregate only)

Date: 2026-12-15. Status: DESIGN PROPOSAL, not accepted. Scientific acceptance and the identity
decision stay with ChatGPT (OM-27 review, comment 10913). No schema change, replay or import has
been run for this design. This document holds no symbols and no ISINs; the per-ISIN list stays in
the git-ignored `data/nse-historical/quarantine-unresolved-isin-2026-12-15.txt`.

## 1. Question

The 2014-2019 bhavcopy import quarantined 942 ISINs because no current NSE EQ row matched them in
the instrument master. The review asks for one consolidated source and schema assessment, per-group
historical observation counts, and a safe replay plan. It also says the current master must not
decide historical eligibility.

## 2. Facts (local, read-only)

Source: the 1,478 staged archives in `data/nse-historical/import-root/` (all single-member, same
header), profiled by a read-only script over the quarantined ISIN list. Output:
`data/nse-historical/quarantine-profile-2026-12-15.json` (aggregate per ISIN, git-ignored).

| Measure | Value |
| --- | --- |
| Quarantined ISINs | 942 |
| ISINs with at least one archive row | 942 |
| ISINs with at least one EQ archive row | 942 |
| EQ observations across all 1,478 archives | 778,936 |
| Other series observations (BE 84,682; BZ 14,605; SM 3,053; IL 551; BL 247) | 103,138 |
| EQ sessions per ISIN: min / median / max | 1 / 840.5 / 1,478 |
| ISINs with fewer than 100 EQ sessions | 77 |
| ISINs with rows in a series other than EQ | 640 |
| ISINs seen under more than one symbol | 62 |

Finding: the reason "no NSE EQ instrument row" describes the current master, not the archives.
Every quarantined ISIN traded as EQ in the archives. The 2026-12-15 notes say the earlier check
found a minimum of 2 sessions in any series; the EQ-only minimum is 1, so one ISIN has a single EQ
session.

Groups from the current master, measured 2026-12-15 by a read-only query (`BEGIN READ ONLY` ...
`ROLLBACK`, user `aura`) over `instrument` joined to the archive profile. Precedence: G1 first, then G2, then G3.

| Group | ISINs | EQ sessions (archives, total) | EQ sessions per ISIN (min to max) | Meaning | Caveat |
| --- | --- | --- | --- | --- | --- |
| G1 | 106 | 111,924 | 5 to 1,478 | Current row exists under the ISIN, series BE or BZ | Excluded by the EQ-only rule; they traded as EQ in the archives |
| G2 | 258 | 218,291 | 7 to 1,478 | No row under the ISIN; a current EQ row has the same symbol under another ISIN | Likely ISIN change; symbols are not unique; not confirmed |
| G3 | 578 | 448,721 | 1 to 1,478 | No row under the ISIN and no current EQ row with a same symbol | Not evidence of delisting; no delisting source in the repo |

Total: 942 ISINs, 778,936 EQ sessions (matches section 2).

Reconciliation with the 2026-12-15 notes (106 / 266 / 570): G1 matches. The notes' G2 and G3
are 8 ISINs off my measurement (266 and 570 against 258 and 578). A second read-only check found
270 ISINs with a same-symbol row in any series (other than their own ISIN) and 258 with a same-symbol
EQ row. I could not reproduce the notes' exact 266 from the same data, so the measured figures above
are the ones to use. The notes' split should be treated as approximate until the notes are
regenerated.

## 3. Schema constraints that decide the options

- `instrument` (V3, V5): one row per (exchange, isin); indices are keyed by segment and symbol. It is
  the current master, upserted daily, rows never deleted. Absence from the latest file means inactive.
- `candle` (V3, V25): parent is `instrument_id`. Its primary key is (instrument_id, bar_interval, ts).
  Any historical bar needs an `instrument` row to exist.
- `nse_bhavcopy_import_selection` (V75): composite FK to `candle` on (instrument_id, bar_interval,
  source, ts). The provenance table therefore also needs an `instrument` row.
- `nse_bhavcopy_absence` (V78): references archive and ISIN per scope. Not yet checked against
  the quarantined set in this design.
- `nse_pit_evidence` (V77): keyed by `instrument_id`. A point-in-time record for a historical-only
  identity also needs an `instrument` row.
- Live consumers read `instrument`. Checked by grep over `src/main/java` on 2026-12-15: most readers
  restrict to the current master with `last_seen_on = (select max(last_seen_on) from instrument
  where exchange = ...)`, among them `CandleRepository`, `CandleSeriesReader` (the lists),
  `ResolverRepository`, `StrategyUniverseRepository`, `MarketOverviewRepository`,
  `PaperTradingService`, `StockMatrixController` and `IntradayWindowReader`. Readers keyed by an id
  already selected elsewhere (`RealtimeHistoricalPrices`, `RealtimeSubscriptionController`,
  `IntradayOpportunityRepository`) inherit that selection. `InstrumentRepository` (provider keys) matches
  on ISIN and loader-owned fields only.
- Implication: the existing current-master filter already excludes any historical-only row whose
  `last_seen_on` is earlier than the latest master date. That is a real isolation mechanism, but it is
  implicit. It depends on `last_seen_on` meaning "seen in the master", so reusing that column for
  archive dates would break it. A scope column is still the clearer contract.
- Not checked: `StrategyRunService` index lookup (filters segment INDEX, so EQ history is unaffected)
  and any reader outside `src/main/java` (scripts, UI API handlers that bypass these classes).

Consequence: candles and provenance are keyed on `instrument.id`. Keeping historical-only identities
out of `instrument` would need a second candle or provenance store. That is a larger change than the
review's "no broad schema mutation" allows.

## 4. Options

**A. Historical-only rows in `instrument`, isolated by a scope column (recommended for review).**
Add `identity_scope` (LIVE_MASTER | HISTORICAL_ONLY, default LIVE_MASTER) and `observed_series`
(or a per-ISIN series table, since 640 ISINs show more than one series). Insert one row per
quarantined ISIN with `first_seen_on` and `last_seen_on` taken from its archive dates. Candles,
selection and PIT evidence then reuse the existing tables unchanged.
- Cost: every live reader must filter `identity_scope = LIVE_MASTER` (resolver, index membership,
  live feed, EOD and backfill selection). Missing one reader lets a historical identity into live use.
- Mitigation: a database view `instrument_live`, and an ArchUnit or IT test that live readers use it.

**B. Separate `historical_identity` ledger plus a separate candle store.**
Full isolation from live trading. Cost: a second candle table, a second provenance FK, and
reproducing the validator and CHECK constraints. Largest change; rejected for now.

**C. Hold the 942 quarantined, import nothing, record the decision.**
No schema change. OM-27 stays PARTIAL without historical coverage for these ISINs. This is the
fallback if the review rejects option A.

Recommendation: A, with the view and the reader test as preconditions. It is the smallest change
that keeps one candle table and one provenance table, and isolation is enforced at the read side.

## 5. Mapping and identity rules

- Do not merge identifiers by symbol. Do not infer delisting or continuity from a missing current row.
- G2 (same symbol, different ISIN): record each pair as a CANDIDATE link with the archive dates of
  both ISINs, the symbol, and the evidence. Promote to a link only after an authoritative source
  confirms it. No such source is in the repo.
- G1 (BE and BZ today, EQ in the archives): keep the observed series per date. Do not rewrite the
  current series of the master row.
- G3: no identity link. Keep the archive ISIN, symbol, series and raw source. Mark
  `identity_scope = HISTORICAL_ONLY` and no current link.
- Distinguish raw ingestion eligibility (the bar exists in the archive for that date) from
  certified economic continuity and point-in-time universe membership. Only the first is in scope.

## 6. Proposed replay plan (not executed)

1. ChatGPT accepts or rejects option A (or C) for the 942 ISINs.
2. Forward-only migration V79 (new columns and the `instrument_live` view). Dry run on a copy of the
   database. No change to existing rows.
3. Reader audit: list each reader of `instrument`, mark live or historical use, and add a test that
   fails when a historical row reaches a live reader.
4. Insert the approved groups as HISTORICAL_ONLY rows, idempotent on (exchange, isin).
5. Replay per scope through the existing importer (same archive hashes, same pinned manifest) with
   the campaign status and absence accounting. No blanket reset of FAILED or IMPORTED scopes.
6. Reconcile: per ISIN, expected archive EQ sessions equal stored candles plus selections, and every
   absence row is tied to a real archive and ISIN. Report mismatches; do not patch them silently.
7. No scientific release, no restricted dates, no spend, no production writes.

## 7. Open items and what was not verified

- Per-group counts: measured (section 2). The first attempt was refused by the access policy; after the
  user approved the read-only query it ran, under `READ ONLY` with rollback. Scratch SQL is in the
  session scratchpad, not the repo.
- Live readers (section 3): checked by grep for the Java code path; SQL outside `src/main/java`
  not checked.
- Whether the 77 ISINs with fewer than 100 EQ sessions cluster in one group: not checked.
- The 8-ISIN difference from the 2026-12-15 notes (section 2): unexplained.
- Whether the minute and intraday tables need any change: out of scope; DAY bars only.
- OM-28 acceptance and the scientific audit remain open; this design does not change them.

## 8. Decision asked of ChatGPT

1. Choose option A, B or C for the 942 ISINs.
2. Confirm that G2 links stay CANDIDATE until an authoritative source exists.
3. Confirm the reader-audit gate before any HISTORICAL_ONLY row is inserted.
