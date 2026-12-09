# Q-005 — Intraday candle recovery integrity

The existing Upstox live recovery loop marked an instrument healthy after any nonempty REST
response, including sparse responses, and used an unordered set that could repeatedly retry the
same instruments. A concurrent feed disconnect could be lost when an older request cleared the set.

This increment retains the existing recovery service and adds generation-fenced acknowledgment,
round-robin bounded batches, verified regular-session windows, completed-minute validation,
finite request timeouts and a transaction for candle and quality persistence. Partial valid
responses are persisted but remain unresolved; a sparse response is not evidence that missing
minutes had no trades. No synthetic candles or special-session hours are assumed.

Acceptance still outstanding: durable per-session recovery obligations across process restarts
and overnight outages, authoritative-vs-live write precedence, evidence for no-trade minutes,
special-session recovery using verified hours, subscription removals, shared provider rate
limiting and actual Upstox recovery acceptance. These are remaining Q-005 scope, not new tasks
that supersede it. Do not activate autonomous paper entry until required data readiness is proven.
