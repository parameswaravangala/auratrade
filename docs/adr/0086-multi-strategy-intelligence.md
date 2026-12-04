# ADR 0086: Multi-strategy intelligence: owner decisions on the design

- Status: accepted (owner approval 2026-12-04, after the ChatGPT design review accepted revision 5,
  commit `f7dcc85`). Each implementation slice still needs the owner's explicit go-ahead
- Date: 2026-12-04
- Related: Issue #155, PR #156, `docs/architecture/multi-strategy-intelligence-design.md`
  (the design; section numbers below refer to it), ADR 0024, 0047, 0048, 0051, 0059, 0060, 0063,
  0069, 0084; research `docs/research/2026-12-04-regime-gated-pullback-reclaim-preregistration.md`

## Context

Issue #155 asked for a design that runs several independent strategies, publishes each one's
ranked recommendations, keeps strategy research apart from account decisions, and never places a
real order. The design in PR #156 went through two ChatGPT reviews (revisions 2 and 3). It left
16 questions for the owner (design section 10). This record states the answers, the ADR changes
they imply, and the consequences of the three answers that differ from the architect's
recommendation.

## Decision

### Owner answers (2026-12-04)

| # | Question | Decision |
|---|---|---|
| Q1 | What is stored per run | Every share's evaluation, whatever the outcome, with its reasons (persistence matrix, design 4.5). Top five is a view |
| Q2 | Unvalidated strategies | May publish picks in research views, labelled "research only". Never account-eligible (design 2.4 invariant) |
| Q3 | Probability before calibration | Field empty, marked `UNCALIBRATED`; the strategy version's measured win rate and sample size shown beside it |
| Q4 | Calibration rule | At least 200 outcomes in total and 50 per score band, fitted only on earlier data. Provisional |
| Q5 | Swing and intraday | **Build both together** (architect recommended swing first; see Consequences) |
| Q6 | Incomplete (PARTIAL) runs | **May create proposals** (architect recommended no), under three rules the owner confirmed on 2026-12-04: the proposal shows a `PARTIAL_RUN` warning with the coverage percentage and missing instruments; paper autonomy never auto-approves it; the proposed share itself must have all its own required data fresh. Coverage and threshold: design 2.6.1 |
| Q7 | Regime shown on the Intelligence Center | ADR 0048 three-state NIFTY 50 regime. Each strategy pins its own methodology and version (design 2.8) |
| Q8 | RGPR v1 pre-registration | Reword the stop placement and the "two closes below EMA20" exit into exact, testable rules, then freeze |
| Q9 | RGPR stop anchor | Actual fill price (`anchor = FILL`, design 2.7). Planned vs actual R recorded; a fill whose risk exceeds the account cap is UNFILLED |
| Q10 | Alerts | Re-announce only on a material change (0.25 R, state, top-N entry or exit); 20 alerts per hour; intraday revisions at most every 5 minutes. Configurable; review after two weeks of real data |
| Q11 | Screens and the Radar | Baselines in comparison views, not strategies in the catalogue. They keep working as today |
| Q12 | First review checkpoint | **After slice 6** (Strategy Studio screens), the only formal checkpoint (architect recommended slice 4). Slice 4 attaches a one-week sample as an early evidence artifact |
| Q13 | Proposed ADRs this builds on | Decided here (next table) |
| Q14 | Several strategies per account | Supported. `SINGLE_STRATEGY` is the default and the only selectable mode until a combination has its own forward evidence and every member is APPROVED |
| Q15 | Proposal entity | `paper_order` in status PROPOSED is the proposal. PROPOSED is never executable; approval only after the approval-time recheck (design 2.6) |
| Q16 | Correlation | Not measured, stated on every allocation, never counted as diversified |

### Changes to earlier ADRs (design 2.9)

| ADR | Change |
|---|---|
| 0024 Paper trading | Amended: the PROPOSED-not-executable invariant and the approval-time recheck (design 2.6) |
| 0047 Scoring profiles | Amended: profiles are stored and versioned before they order candidates for any account |
| 0051 Strategy validation lifecycle | Accepted, and extended by the earlier statuses DRAFT to FORWARD_TESTING (design 6.1). Every transition needs an evidence reference |
| 0059 Intraday signal candidates | Accepted as the first intraday detectors. Detection moves from `marketdata` into `IntradayStrategy` implementations without changing behaviour (replay parity test) |
| 0060 Intraday opportunity lifecycle | Accepted; its states map onto the recommendation lifecycle (design 3.3) |
| 0063 Paper strategy account binding | The one-binding rule (V20 `uq_strategy_lifecycle_paper_account`) is superseded by a binding table with priority and risk budget. The database keeps one active binding while the account is `SINGLE_STRATEGY` |
| 0069 Strategy-driven paper trading, section 1 | Amended: an account binds a set of frozen versions; all section 1 rules apply to each member; per-trade attribution is a precondition |

### Build order

Both styles are built together (Q5). Design section 9 is authoritative; in short:

- Shared slices 1 (descriptor), 2 (regime), 3 (stored runs and evaluations), 4 (recommendations,
  both time keys and `setup_key`), 5 (catalogue and config), 6 (UI for both styles).
- Intraday track alongside: I1 `IntradayStrategy` and host with the ADR 0059 detectors moved out of
  `marketdata` (after slice 1), I2 intraday runs (with slice 3), I3 intraday recommendations and
  alerts (with slice 4), I4 intraday context and ranking (ADR 0084 slice 3).
- **Formal review checkpoint after slice 6** (Q12).
- Then slices 7, 8, 8b, 9 (RGPR, after the Q8 rewording), 10. Intraday paper account (ADR 0084
  slice 4, blocked until square-off time and intraday charges are verified at the source) and
  intraday evidence (ADR 0084 slice 5) stay later.

### Approval safety

Every operation that changes an account's committed budget locks the account row first
(`PaperRepository.lockStatus`, as `AccountLifecycle` and `AccountReset` do), then rechecks budgets
counting approved but unfilled orders. Concurrent approvals cannot together exceed any account or
strategy limit (design 2.6.2, tests F14 and F15).

## Consequences

The three answers that differ from the architect's recommendation, each with a safeguard that
does not change the decision:

- **Q5, both styles together.** More work in parallel for one person, and intraday detectors have
  no backtest or gate yet. Safeguard (already in the design): intraday picks are research-only
  under Q2 until an intraday strategy passes its own pre-registered gate (ADR 0084 slice 5), so
  building early adds visibility, not trading risk. The square-off time and intraday charges must
  be verified at the source before any intraday paper account exists (ADR 0084).
- **Q6, proposals from PARTIAL runs.** A proposal can come from a run that saw, say, 85% of its
  universe. The owner's three rules (above) keep it safe: the candidate's own data is complete,
  the coverage and gaps are shown, and a person always decides. FAILED_CLOSED runs create nothing.
- **Q12, review after slice 6.** Real output is reviewed later, after the UI is built on the
  recommendation contract. If the contract needs changes, the UI changes too. Mitigation: slice 4
  ends with a short written sample of one week's stored recommendations attached to its PR, so a
  contract problem can still be caught early without a formal checkpoint.

Other consequences:

- Nothing here establishes that any strategy is profitable. No strategy has passed its gate;
  every one must pass its own pre-registered out-of-sample gate and forward test before it is
  account-eligible.
- Storage grows by an estimated 2 to 5 GB a year (design 4.4), to be measured in slice 3.
- Until a strategy is APPROVED, slices 8 to 10 produce only read-only views; no strategy creates a
  paper order.
- Implementation proceeds slice by slice, each with the owner's explicit go-ahead.

### Conditions carried into implementation (from the accepting review)

- Every budget-changing path takes the account lock before any status, cash, risk or order-state
  read that informs its decision. F14 and F15 run against real PostgreSQL (Testcontainers).
- `PARTIAL_RUN` proposals are excluded from every autonomy path, including bulk and background
  approval.
- Intraday recommendations stay research-only until their own pre-registered gate and forward
  evidence pass. No intraday paper account until the square-off time and charges are verified at
  the source.
- Fail-closed strategy eligibility, the approval-time recheck, the PROPOSED-not-executable
  invariant and the NOT MEASURED correlation status are kept.
- No live trading is authorised by this ADR.
