# ADR 0054: Point-in-time market context evidence

- Status: Accepted
- Date: 2026-12-01
- Scope: sector, institutional, fundamental, news and corporate-event context

## Decision

AuraTrade will treat non-OHLCV context as immutable, versioned evidence with an explicit source-availability timestamp. Context providers must answer an as-of query; they must never return the latest value and let a caller assume it was historically available.

Every observation records:
- context type and subject (instrument, issuer, sector, market or index);
- source and stable source-record identity;
- event/effective period (when the fact applies);
- source publication/availability timestamp (when a market participant could first know it);
- ingestion timestamp (when AuraTrade received it), kept separate from source availability;
- revision identity and optional superseded observation;
- source timestamp quality, payload schema version, raw/normalized payload and provenance.

## Point-in-time eligibility

For a decision timestamp T, an observation is eligible only when:
1. its source-availability timestamp is present, trustworthy and <= T;
2. its effective period includes the relevant date, where applicable;
3. its revision was itself available by T;
4. it is not a retraction/correction that became available after T.

Ingestion time is never substituted for publication time. This allows a historical archive to be replayed only when the provider supplies trustworthy historical publication timestamps. If it does not, that observation is unavailable for historical replay even if its current value is known.

Daily EOD-derived sector metrics become available only after the sector/index session close and ingestion/processing completion. They must not influence a signal evaluated before that availability time. Historical sector membership must be point-in-time effective-dated; today's constituents must not be projected backwards.

Fundamental observations use the filing/result publication timestamp, not the fiscal period end. Institutional observations use the exchange/depository disclosure timestamp, not the transaction/holding period alone. News and corporate events use the earliest verifiable public timestamp; later edits, corrections and retractions are separate revisions.

## Provider boundaries

Four independently replaceable providers are introduced:
- SectorContextProvider: sector/index returns, breadth, relative strength, sector membership and rotation.
- InstitutionalContextProvider: FII/DII flows, bulk/block deals and promoter holding disclosures.
- FundamentalContextProvider: financial statements, ratios, valuation inputs and filing metadata.
- NewsEventContextProvider: news, exchange announcements, regulatory events, sentiment and event taxonomy.

Each provider returns evidence plus freshness, provenance, timestamp quality and explicit unavailable reasons. Provider failure or stale data never becomes a zero score. The discovery engine reports missing context and renormalizes only across explicitly available factors; it must show coverage so a score based on partial evidence cannot masquerade as a fully informed score.

## Snapshot and replay

At signal close, AuraTrade captures the provider outputs selected by the decision timestamp into a new composite schema version (the existing ohlcv-v1 remains unchanged). The same immutable payload is attached to historical simulated trades and durable paper BUY proposals. Subsequent revisions may enrich future decisions but must never rewrite old snapshots.

A replay at T queries only observations available at T and effective at T. Tests must include late publication, late ingestion, revised filings, corrected news, retractions, missing timestamps, stale feeds, after-close publication, and point-in-time sector membership.

## Rollout

1. Add append-only observation storage and provider contract.
2. Implement source adapters and timestamp-quality policies per licensed source.
3. Add as-of provider queries and PIT regression tests.
4. Add composite context snapshot version and persist it with backtest and paper evidence.
5. Expose context coverage/freshness/provenance in discovery and Failure Intelligence.

No provider may be marked production-ready until its source timestamps and historical archive semantics have passed contract tests. No external source is assumed to provide all required fields.
