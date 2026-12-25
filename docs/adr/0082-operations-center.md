# ADR 0082: Operations Center

- Status: Accepted (owner request 2026-12-03; design mock-up approved the same day); page layout replaced by ADR 0094
- Date: 2026-12-03
- Related: ADR 0017 (scheduled jobs), 0050 (execution jobs), 0018/0078 (backfill), 0080 (jobs
  dashboard)

## Context

The jobs dashboard (ADR 0080) answers "what is each job doing". The owner also wants one screen
for the whole platform: is everything fine, how far tonight's chain got, what failed, what runs
now, and how the process and its services are doing. The owner's brief asked for a health score,
counts of "active jobs", resource charts, service health, an AI root cause and an ops copilot, in
a dense operations-console look.

## Decision

1. A V2 screen `/v2/operations` over one read-only endpoint, `GET /api/v1/operations/overview`
   (dev profile until authentication), built in `operations.OperationsService` and the pure
   `OperationsCalculator`. Its controls are the jobs dashboard's (Run now).
2. **No score.** The status is a count of named checks (every scheduled job, schedules, the
   trading calendar, long runs in the last 24 hours, the database, the local LLM): FAILING if any
   check fails, ATTENTION if any warns, else HEALTHY. OFF checks are left out of the count.
3. **The nightly chain** is fixed in code in the order each job waits for the one before:
   instrument-master, eod-candles, price-adjustments, discovery-ranking, paper-trading,
   shadow-paper, watchlist-auto. Jobs not in the chain (backfill) show as active jobs.
4. **Today** is the IST day. Counts and the timeline read `job_run` rows started since IST
   midnight; successful backfill batches are folded into one timeline line.
5. **Alerts** are derived, never stored: a failed or stuck job, a plan that cannot be made, a job
   that failed earlier today and succeeded since (information), an uncovered next year, failed
   long runs, backfill requests with failed items, and services that warn or fail.
6. **Services** are probed on each request: PostgreSQL (`select 1` time), the job scheduler, the
   Upstox live feed status, Ollama (`GET /api/version`, 800 ms timeout, cached 30 s), the trading
   calendar and the backfill queue.
7. **Resources** come from Micrometer (the values Spring Actuator serves): heap, process and
   system CPU, DB connections in use, live threads. A daemon thread samples them every 30 s and
   keeps the last hour in memory; samples start again after a restart.
8. **Look:** an original, dense operations-console style (graphite panels, 1 px rules, square
   corners, monospace labels, colour only for status). We never copy another product's
   interface.

Left out on purpose: news pipeline, alert engine and queue throughput (they do not exist yet), and
Upstox calls per minute (the rate limiter has no counter yet).

## Consequences

- The page polls every 30 s, or 10 s while something runs; each poll runs the jobs dashboard
  queries plus one `select 1` and at most one Ollama call per 30 s.
- The second slice (below) adds "Explain" on a job and an ops copilot.

## Second slice: Explain and the ops copilot (2026-12-04)

9. `POST /api/v1/operations/explain {job}` and `POST /api/v1/operations/ask {question}` (dev
   profile, JSON only so a plain web form cannot spend budget). `operations.OpsCopilot` builds a
   fact sheet in Java (Explain: the job's status, schedule, owed window, lock, typical duration,
   its place in the chain and the job before it, its last 8 runs with details, its alerts and the
   other non-OK checks; Ask: the whole overview and the 15 latest events), plus fixed pointers to
   the runbooks and dev endpoints. The model is `ADHOC_CHAT` at temperature 0 through
   `LlmGateway`; budget and tier rules apply as for every agent.
10. **Grounding** as in ADR 0073: numbers in the reply that the facts lack are returned as
    `unverifiedNumbers` and shown as a warning; the facts the model was given are shown under the
    answer. The number check moved to `llmgateway.NumberGrounding` so both copilots share it.
11. **Read-only.** Run details and errors can hold outside text, so the prompt treats the facts as
    data, and the answer is text on the page. Nothing in it can start, stop or change a job; the
    only controls stay the person's own buttons.
12. Explain runs only on click (the inspector, or an alert about a chain job), never on poll.
