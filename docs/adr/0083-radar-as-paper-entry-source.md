# ADR 0083: The Radar as a paper entry source, and screen vs Radar

- Status: Accepted (owner decision 2026-12-04)
- Date: 2026-12-04

## Context

Paper account 2 (`auto-swing-1`, autonomous since 2026-12-03) bought from the screen
`relative-strength-leaders`. That screen picks the biggest six-month winners against Nifty 50
(ADR 0020), and it has backtest evidence (ADR 0022, 0023). The Opportunity Radar shows the stored
discovery ranking (ADR 0067, 0071). That ranking scores setups showing now: breakouts, pullbacks,
volume and 52-week highs. The two lists barely overlap: on 2026-12-03, one share was in both top
tens. The owner could see only the Radar in V2. They decided that the autonomous account should
follow the Radar, and buy from the newest stored ranking as of 9 AM.

## Decision

1. **Radar entry source.** An account may name `discovery-radar` in place of a screen (opening,
   or a new settings version, ADR 0079 slice 5). Its entries are the top 10 shares that qualify
   (score 60 or more with a pattern tag) in the stored ranking for that same session, in Radar
   order. The rest of the paper rules are unchanged: risk sizing, the ATR stop, the holding
   limit, the regime filter, the 09:15 deadline and autonomous approval. The order detail reads
   "Radar #n, score s: tags". `discovery-radar` is not a `Screen`, so it never enters
   backtests, the strategy gate or selection.
2. **Fail closed, and wait.** A session is never filled with an older ranking.
   - While a session's ranking is not stored, the paper job skips that Radar account and its
     later sessions. Other accounts still run.
   - The job's plan starts from the earliest session any active account still owes, so the
     skipped account is processed on a later run.
   - A manual `/process` records a note and proposes nothing.
3. **Morning run.** The paper job also runs at 09:00 IST on weekdays
   (`auratrade.jobs.paper-trading.morning-cron`), before the 09:15 decision deadline. The ranking
   is computed once each evening from end-of-day data. The 09:00 run catches a ranking stored
   after the last evening run (23:45), so the newest ranking as of 9 AM is the one used.
4. **Screen vs Radar.** `GET /api/v1/market/screen-vs-radar?screen=` is read-only. It returns a
   screen's shortlist for the latest stored Radar session, next to the Radar's top 10. Each share
   is marked with its rank in the other list, along with the overlap and how many shares qualify.
   V2 Opportunity Radar shows it as the "Screen vs Radar" panel, with the paper accounts that
   follow each list.

## Consequences

- The Radar has no portfolio backtest. A Radar account is a forward test only, and its results
  must not be read as evidence for the screen, or the reverse.
- If the discovery-ranking job fails for a session, a Radar account holds that session. Its
  fills and exit proposals wait too, until the ranking is stored, for example by
  `POST /dev/discovery/rankings?asOf=`. The job detail says "waiting for the Radar ranking".
- Changing `auto-swing-1` is a new settings version, effective from the next trading day.
  Positions already held keep their stop and holding limit. Performance is shown per version.
