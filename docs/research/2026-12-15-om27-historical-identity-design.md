# OM-27: historical identity design for the 942 quarantined ISINs (aggregate only, revision 3)

Date: 2026-12-15. Status: DESIGN PROPOSAL, not accepted, not executed. Scientific acceptance and the
identity decision stay with ChatGPT (OM-27 review, comment 10913; PR review, comment 7727054733).
No schema change, replay, import or Jira post has been made for this design. This document holds no
symbols and no ISINs. The per-ISIN lists stay in the git-ignored `data/nse-historical/` folder.

Revision 2 applies the PR review (7727054733): reuse existing instrument rows, dated archive
evidence, a live/historical scope contract, a corrected candle key and absence key, a one-to-one
reconciliation rule, and the licensing gate. Changes from revision 1 are marked in section 9.

## 1. Question

The 2014-2019 bhavcopy import quarantined 942 ISINs because `resolveInstruments` found no NSE
instrument row with series EQ for them. The review asks for one source and schema assessment,
per-group observation counts, and a safe replay plan. The current master must not decide
historical eligibility.

## 2. Evidence (pinned, read-only)

Archives: 1,478 staged files in `data/nse-historical/import-root/`, each a single CSV member.
Header layouts: 1,477 archives end with a trailing comma after the ISIN column; 1 archive (the
2017-07-10 file) has no trailing comma. Both are accepted by the importer (PR #239). Rev. 1 said
"same header"; that was wrong.

Pinned hashes (SHA-256):

| Artefact | Hash |
| --- | --- |
| Quarantine list, 942 lines (`quarantine-unresolved-isin-2026-12-15.txt`) | `30640a0ec318e586520c778bbd6078074c29acb4657576b7cbdf2f838b73e863` |
| Profile JSON (`quarantine-profile-2026-12-15.json`) | `a3d974fa8436f22f4ddf4f5ba761962a3db87d7d54f471c94b23acd23c719950` |
| Group query (scratch SQL, `BEGIN READ ONLY` ... `ROLLBACK`) | `a035a054e9f8e3959a57d36e77c0afb056a3d9a94e2f73d237e0c6532b73601c` |

Counts over the 942 ISINs, all 1,478 archives:

| Measure | Value |
| --- | --- |
| Rows, all series | 882,074 |
| Distinct (trading date, ISIN) pairs, all series | 881,277 |
| Pairs with more than one row (different series on the same date) | 797 |
| EQ rows | 778,936 |
| Distinct EQ (trading date, ISIN) pairs | 778,936 |
| EQ pairs with more than one EQ row | 0 |
| Non-EQ rows (BE 84,682; BZ 14,605; SM 3,053; IL 551; BL 247) | 103,138 |
| Archives containing at least one quarantined row | 1,478 |
| ISINs with at least one EQ row | 942 |
| EQ sessions per ISIN: min / median / max | 1 / 840.5 / 1,478 |
| ISINs with fewer than 100 EQ sessions | 77 |
| ISINs seen under more than one symbol | 62 |

Finding: the quarantine reason describes the current master, not the archives. Every quarantined
ISIN has EQ observations in the archives.

## 3. Groups against the current master

Measured 2026-12-15 by a read-only query over `instrument` joined to the archive profile
(precedence G1, then G2, then G3):

| Group | ISINs | EQ sessions (total) | Current instrument row | Meaning |
| --- | --- | --- | --- | --- |
| G1 | 106 | 111,924 | Exists under the ISIN, series BE (74) or BZ (32) | Already has an instrument ID |
| G2 | 258 | 218,291 | None under the ISIN; a current EQ row has the same symbol under another ISIN | Possible ISIN change; not confirmed |
| G3 | 578 | 448,721 | None under the ISIN, and no current EQ row with the same symbol | Not evidence of delisting |

G2 + G3 = 836 ISINs that need new rows. The G1 rows already exist (unique on exchange and ISIN), so
they are reused, not inserted again. The query confirms there is no row under the ISIN for any of
the 836 (the `exact` set contains only G1), which the unique index then enforces.

Reconciliation with the 2026-12-15 notes (106 / 266 / 570): G1 matches. The notes' G2 and G3 are
8 ISINs off (266 and 570 against 258 and 578). A second check found 270 ISINs with a same-symbol row
in any series and 258 with a same-symbol EQ row. The notes' exact 266 cannot be reproduced from the
same data. This is unresolved; the measured figures are used here, and the notes must be regenerated
from the pinned query before the split is quoted as certified.

## 4. Schema facts (verified in the repo)

- `instrument` (V3, V5): unique on (exchange, isin) where isin is not null; NOT NULL on
  trading_symbol, series, segment, instrument_type, tick_size, lot_size, first_seen_on, last_seen_on.
  The current master; upserted daily; rows never deleted.
- `NseBhavcopyImporter.resolveInstruments` (lines 18 to 37): for each allowlisted ISIN it selects
  `where exchange = 'NSE' and series = 'EQ' and isin = :isin` and requires exactly one row. So
  historical ingestion cannot run as is: the resolver must change to unique NSE identity plus a dated,
  validated EQ observation. It must not use the current series or an arbitrary segment.
- `candle` primary key (V25): (instrument_id, bar_interval, source, ts). Rev. 1 omitted `source`.
- `nse_bhavcopy_import_selection` (V75): composite foreign key to `candle` on (instrument_id,
  bar_interval, source, ts); primary key (archive_id, instrument_id).
- `nse_bhavcopy_absence` (V78): primary key (archive_id, isin); reason `NO_EQ_OBSERVATION` only. Its own
  comment says an absence means the archive had no EQ row for the ISIN. It is not evidence of non-listing
  and never evidence that the day is complete. It does NOT mean "no row at all": an ISIN can have only
  non-EQ rows in the same archive and still be recorded as NO_EQ_OBSERVATION. Rev. 2 wrongly equated
  absence with no row.
- `nse_pit_evidence` (V77): keyed by instrument_id.

Consequence: candles, provenance and PIT evidence all reference `instrument.id`. Historical rows
therefore need an `instrument` row. A second candle or provenance store (option B) is the only way
around that.

## 5. Options

**A. Scoped rows in `instrument`, reusing G1 IDs (revised; approved as direction in review, not as execution).**

- G1: reuse the existing 106 IDs. Do not change their series, segment or any live classification.
- G2 and G3: insert 836 HISTORICAL_ONLY rows after the uniqueness check in section 3 passes.
- New columns (forward-only migration): `identity_scope` (LIVE_MASTER | HISTORICAL_ONLY, default
  LIVE_MASTER, NOT NULL); and a dated archive observation table `historical_identity_observation`
  keyed by (archive_id, isin, series, symbol). Every observed series and symbol is retained: the 797
  pairs with rows in two series on one date are kept as two observations, not collapsed. A duplicate or
  conflicting row within the same (archive, isin, series) is a separate rejection rule for EQ candle
  selection (exactly one EQ observation per archive and ISIN may become a candle); it never deletes or
  merges observations. `symbol` is display-only and is not part of resolver identity.
- Master dates stay master dates. `first_seen_on` and `last_seen_on` keep their meaning: the first and
  last date the live master listed the security. For a HISTORICAL_ONLY row they are NULL, and a CHECK
  requires NULL for that scope. Archive bounds live only in `historical_identity_observation`. Nothing
  is fabricated as a listing or master date.
- Other NOT NULL columns of a historical-only row: `segment`, `instrument_type`, `tick_size`, `lot_size`,
  `trading_symbol` and `series` become nullable under a conditional CHECK: a HISTORICAL_ONLY row may hold NULL
  for unknown master fields; a LIVE_MASTER row must keep every current requirement. No invented `CM` or
  `EQUITY` default: use an existing canonical NSE equity segment or type value only where the repo supports
  it, otherwise NULL. `trading_symbol` is display-only (not resolver identity); show the latest archive
  symbol from the observation table.
- Live view: `instrument_live` = rows with scope LIVE_MASTER, and last_seen_on = the latest date among
  LIVE_MASTER rows of the same exchange and master universe. The scope filter comes first, so a historical
  row can never move the latest master date.
- Promotion: explicit only. A HISTORICAL_ONLY row becomes LIVE_MASTER only through validated master
  ingestion that matches its (exchange, isin). It keeps the same ID and provenance, and the metadata and
  provider-key updates happen in one transaction. On a conflicting identity the ingestion fails closed.
  Historical ingestion never activates a row by itself.

**B. Separate `historical_identity` ledger plus a separate candle store.** Full isolation. Cost: a
second candle table, a second provenance foreign key, and reproducing the validator and CHECK
constraints. Largest change; not recommended now.

**C. Import nothing for the 942 ISINs; record the decision.** No schema change. OM-27 stays PARTIAL
without historical coverage for these ISINs. The fallback if option A is rejected.

Recommendation: A, with the reader audit (section 6) and the loader tests as preconditions before any
HISTORICAL_ONLY row exists.

## 6. Reader audit (required before any insert; not yet performed)

Grep over `src/main/java` on 2026-12-15 found readers that restrict to the current master with
`last_seen_on = (select max(last_seen_on) from instrument where exchange = ...)`, among them
`CandleRepository`, `CandleSeriesReader`, `ResolverRepository`, `StrategyUniverseRepository`,
`MarketOverviewRepository`, `PaperTradingService`, `StockMatrixController` and
`IntradayWindowReader`. Grep is not enough. The audit must cover, one by one:

- provider-key resolution (`InstrumentRepository`, `IntradayOpportunityRepository`)
- direct ID endpoints and any read by instrument ID
- subscriptions (`RealtimeSubscriptionController`, `RealtimeHistoricalPrices`)
- schedulers and jobs (EOD, backfill, discovery ranking, paper, price adjustments, watchlist)
- watchlists and paper orders (`PaperTradingService`, `paperbroker` readers)
- index and strategy readers (`StrategyRunService`, `StrategyUniverseRepository`)
- scripts and SQL outside `src/main/java`, and UI API handlers that bypass these classes

The audit output is a table: reader, live or historical use, filter applied, status. A test must fail
when a HISTORICAL_ONLY row reaches a live reader.

## 7. Mapping and identity rules

- Do not merge identifiers by symbol. Do not infer delisting or continuity from a missing current row.
- G2 links are CANDIDATE only. Promote a link only with an authoritative source. None is in the repo.
- G1: keep the observed series per date. Do not change the master row.
- G3: no identity link. Keep archive ISIN, symbol, series and the raw source per date.
- Raw ingestion eligibility (an archive bar exists for that date) is kept separate from certified
  economic continuity and point-in-time universe membership. Only the first is in scope.

## 8. Reconciliation and replay plan (not executed)

Reconciliation is one-to-one, per archive and ISIN:

- Expected: each distinct EQ (trading date, ISIN) pair from the pinned archives (778,936 in total
  across the 942 ISINs, before scope and campaign filtering; the per-scope figure is to be reported).
- Actual: exactly one candle with source NSE_BHAVCOPY_RAW and one selection row for that pair.
- Duplicate EQ rows for one pair: 0 observed; any future duplicate is a mismatch, not a merge.
- Non-EQ rows (103,138 in total; 797 pairs also have a row in another series on the same date) are
  observations only. They are not imported under the EQ policy, and they are not absence.
- Absence (V78 `NO_EQ_OBSERVATION`) is kept as recorded. For each archive and allowlisted ISIN that has
  such an absence, classify from the observation table, without inferring non-listing:
  `NON_EQ_OBSERVED` if the archive has any non-EQ observation for the ISIN; `NO_ROW` if it has none.
  The two classes sum to the V78 row count for the same archives. The classification is derived, not
  stored in V78, which is append-only.
- Mismatches are reported, not patched silently.

Replay steps:

1. ChatGPT accepts A (or C) and the revised rules above.
2. Forward-only migration: scope column, observation table, nullable master columns under CHECK,
   `instrument_live` view. No existing row changes.
3. Reader audit (section 6) and integration tests: negative live access, loader collision and promotion.
4. Insert the 836 HISTORICAL_ONLY rows (idempotent on exchange and ISIN). Reuse the 106 G1 IDs.
5. Replay per scope through the existing importer with the pinned manifest and campaign status. No
   blanket reset of FAILED or IMPORTED scopes. Do not repeat accepted ingestion.
6. Reconcile as above.
7. Licensing gate: no production use, no scientific release, no restricted dates, no spend, no
   production writes, until the permitted-use review in section 10 is complete.

## 9. Changes from revision 1

- Section 4 added: resolver requires series EQ; candle key includes source; absence key is archive and
  ISIN.
- G1 reuses its 106 instrument IDs; only 836 rows are new.
- Dated archive evidence in its own table; master dates kept separate and NULL for historical-only rows.
- Live view filters scope before taking the latest master date; loader collision and promotion specified.
- Reader audit is a required list, not a grep result.
- Reconciliation is one-to-one per archive and ISIN.
- Header claim corrected to two layouts.
- Pinned hashes and distinct-versus-row counts added.
- CLAUDE.md edit: see section 10.

Revision 3 (review 7727186641):
- Observation key is (archive, isin, series, symbol); all cross-series rows retained; EQ duplicate
  conflicts are a separate selection rule.
- V78 `NO_EQ_OBSERVATION` semantics preserved; `NON_EQ_OBSERVED` vs `NO_ROW` derived from dated evidence.
- Nullable unknown master fields with conditional constraints; no invented CM or EQUITY defaults.
- Symbol is display-only; promotion is explicit, atomic and fail-closed; live view partitioned by exchange
  and master universe.

## 10. Licensing and permitted use

Official NSE archives contain historical observations. This document makes no claim about automated
collection rights, and it does not assert that free delisted-share data exists. None has been verified
outside the repo. Any production use of the archives needs the permitted-use and licensing gate to be
complete first.

## 11. Open items and what was not verified

- The 8-ISIN difference from the notes (section 3): unresolved.
- Live readers outside `src/main/java`, and the full audit in section 6: not done.
- Whether the 77 ISINs with fewer than 100 EQ sessions cluster in one group: not checked.
- Per-scope expected counts for reconciliation: not yet computed.
- Whether the minute and intraday tables need any change: out of scope; DAY bars only.
- OM-28 acceptance and the scientific audit remain open; this design does not change them.

## 12. Decisions asked of ChatGPT

1. Accept option A (with the reused G1 IDs and the 836 new rows), or choose C.
2. Accept the nullable master fields with conditional constraints, and NULL rather than invented segment,
   type or symbol defaults.
3. Confirm the observation key (archive, isin, series, symbol) and the derived NON_EQ_OBSERVED / NO_ROW
   classes.
4. Confirm G2 links stay CANDIDATE until an authoritative source exists.
5. Confirm the reader audit and the loader collision and negative-access tests as preconditions for any insert.
6. Confirm the permitted-use gate in section 10 before any production use.
