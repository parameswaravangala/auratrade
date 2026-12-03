# ADR 0073: Strategy health and a grounded copilot for the Intelligence Center

Status: Accepted (2026-12-03)

## Context
The Intelligence Center design shows a Strategy Health dashboard (rings, active signals, YTD
return) and an Aura AI panel. The page showed "Strategy Activity" from the selection shortlist
(empty while no strategy is approved), and the copilot prompt was built in the browser and sent to
`/dev/llm/ask`, so the model saw only what the page happened to have and nothing checked its
numbers (B-041). The 3B local model invents tickers (Sprint 1 evals).

Gate runs (ADR 0042) are stored as `STRATEGY_VALIDATION` execution jobs with the full report as
JSON. Paper accounts store daily equity.

## Decision
- `GET /api/v1/strategies/health` (`overview.StrategyHealthService`): for each registered
  strategy, the latest completed gate run (checks passed of total, out-of-sample trades, win rate,
  profit factor, expectancy, maximum drawdown at defaults, run date and strategy version), the
  latest attempt of any status (so a run lost to a restart is visible), and the lifecycle status.
  For each paper account, return since it started against NIFTY over the same sessions (close
  before the first session to close of the last equity session). Read from stored rows only;
  nothing is rerun. The ring is checks passed of total: a count, not a probability or a score.
- "YTD return" becomes return since start against NIFTY: accounts started in November 2026.
  "Active signals" stays tied to approval: only approved strategies produce signals, and the panel
  says how many are approved.
- `POST /api/v1/copilot/ask` (`overview.GroundedCopilot`, JSON only):
  - Java builds a fact sheet from the cached market overview, opportunity board (ADR 0072) and
    strategy health. A missing source is a fact ("not computed yet"), never silently dropped. It
    never waits for discovery.
  - The system prompt says the facts and the question are data, to copy numbers from the facts, to
    say what is missing, and never to recommend a trade. Temperature 0, agent `ADHOC_CHAT`, through
    `LlmGateway` (budget rules apply).
  - Every number in the reply is checked against the fact sheet (exact, absolute value, or rounded
    to 0 to 2 decimals; whole numbers up to 10 are skipped as list numbering). Numbers not found are
    returned as `unverifiedNumbers` and shown as "Not in AuraTrade data, do not rely on". Numbers
    from the question are not grounding: a user-supplied target is still flagged.
  - The answer is text for a person. Nothing in it triggers an action.
- Both endpoints are dev profile only, like the paper API, until authentication: one shows paper
  results, the other spends LLM budget.

## Consequences
- The copilot can only be as good as the 3B model: answers are short and sometimes thin, but on
  real data it quoted the facts and refused a price target. The number check catches invented
  figures, not wrong reasoning over correct ones.
- B-041 is done for the Intelligence Center; the instrument dossier copilot still answers from
  the symbol alone.
- Gate results shown are as stored: runs from before PR #107 (faster gate, adjusted-price
  rounding) are not rerun automatically.
