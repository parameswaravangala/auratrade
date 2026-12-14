# OM-27 offline historical replay v2

Diagnostic research code from ChatGPT's OM-27 #10824–10825 implementation. Not part of the signed Omega evaluator. No network, database writes, data acquisition or scientific certification. All output is aggregate diagnostics; status remains UNVERIFIED_DENOMINATOR.

From the AuraTrade checkout root:

    python scripts/research/om27/replay_v2/adapter.py --root data/nse-historical --calendar src/main/resources/calendar/nse-calendar.csv

Preflight reads the existing parse-manifest.json, rows.jsonl, monthly-summary.csv under constituent-parse, and MANIFEST.txt. For a full replay append:

    --identity data/nse-historical/replay/identity.csv --ledger data/nse-historical/replay/ledger.json --observed data/nse-historical/replay/observed.json

These are proposed local destinations, not claims that the files exist. No row-level data is to be committed or exported. Use only already staged development evidence.

Identity CSV: date,printed_symbol,security_id,sha256. One explicit dated stable security identity per snapshot row; preserve source and ISIN/series lineage upstream. Do not infer identity across dates.

Ledger JSON fields: partition (development), anchor, events, coverage. Anchor: as_of (before first session), available_from (nullable), members (unique stable IDs), source_id, sha256. Event: event_id, revision (consecutive from 1), effective (session date), available_from (nullable), security_id, direction (ADD/REMOVE), source_id, sha256. Coverage entry: start,end,source_id,sha256. Do not invent coverage or publication dates. Empty coverage means uncertainty; month-end agreement is not proof of daily continuity.

Observed JSON fields: observed_sources (list of sources), observed_keys (array of objects with date, security_id, source). Include only authorized local development-period keys with reviewed identity mapping. Keep price sources separate. Presence is not validity.

No signed evaluator contract changes, no raw data, no gate release. The original downloadable package includes the 20 synthetic tests; this branch exists for local execution handoff and independent review, not merge acceptance. Actual real data execution remains pending.
