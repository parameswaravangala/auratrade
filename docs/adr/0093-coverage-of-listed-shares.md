# ADR 0093: Shares too new to NSE do not count against a strategy run's coverage

Status: accepted (owner decision, 24 December 2026).

## Context

A strategy run is COMPLETED only when at least 90% of its shares could be assessed. On 23 December four of five runs
stopped at about 80%. Most of the shortfall was not missing data: about 300 shares were listed on NSE after the first
day the check needs, so NSE has no earlier price for them.

## Decision

- Coverage = assessed shares / shares listed on NSE long enough for the check. The 90% threshold is unchanged.
- A share is left out of the count only when every session it lacks is before its listing date in NSE's own list of
  securities. A gap since the listing, an unknown listing date, or a stored price older than the listing keeps it in.
- It is still `NOT_EVALUATED`, with "Too new to NSE" and the date as the reason. It can never become a candidate.
- The list (`EQUITY_L.csv`) is fetched after the morning instrument load and after startup, into `nse_listing`. A failed or
  cut-off download keeps the last good list. With no list at all, every share counts, as before.
- The rule's name and the number left out are part of the run's stored inputs, and the input schema is now `v2`, so a run
  under this rule never takes the place of an earlier one. Stored runs are not changed.

## Consequences

Measured on 23 December with NSE's list of 24 December: 79.67% becomes 91.84% (high-52w-momentum), 80.85% becomes 92.12%
(three strategies), 91.62% becomes 94.03% (momentum-breakout). Those strategies may then publish recommendations.
