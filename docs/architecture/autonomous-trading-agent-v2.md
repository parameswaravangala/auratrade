# Autonomous Trading Agent V2

20 December 2026 · Implementation specification · Paper only · Activation disabled

The trader decides whether to enter, wait, decline, size, protect or exit a position. It can hold all capital in cash. Customer simulation and the conversational companion are separate features. Success means reproducible decisions, controlled downside and independently measured net outcomes. Trading frequency and win rate alone are insufficient.

## Start here

Read [the execution queue](../execution-queue.md) and root [AGENTS.md](../../AGENTS.md). Start the V2 audit with [SCRUM-65](https://parameswara-vangala.atlassian.net/browse/SCRUM-65). Check main and open branches first. This document defines acceptance criteria. The queue controls sequence. No feature in this document is evidence of implementation or authority to trade.

| Queue | Jira | Work | Acceptance |
| --- | --- | --- | --- |
| Q-027 / Q-007 | [SCRUM-65](https://parameswara-vangala.atlassian.net/browse/SCRUM-65) | Audit autonomous paper decisions and verify lock safety. Start here. Compare main and pending PRs, map reusable paths, missing safeguards and evidence. Reconcile Q-007 against merged code. | Publish the capability matrix. Test deadline crossing under lock, concurrent approvals, account closure, switch revocation and restart on PostgreSQL. Verify exits progress without entry rankings. Record unresolved checks before Q-008. |
| Q-008 | [SCRUM-66](https://parameswara-vangala.atlassian.net/browse/SCRUM-66) | Record independent paper decisions and immutable order intent. After Q-004 and Q-007. Extend SCRUM-24 with account-specific decisions. | Replay identical inputs deterministically. Record alternatives, versions, timestamps, costs, expiry and reason codes including WAIT, REJECT and NO_TRADE. Prove duplicate processing creates no extra intent. |
| Q-009 | [SCRUM-67](https://parameswara-vangala.atlassian.net/browse/SCRUM-67) | Reserve paper capital and veto portfolio risk violations. After Q-008. Cover concurrent automatic and manual writers. | Test scarce cash, fees, slippage, pending buys, duplicate exposure, slot limits, drawdown and missing prices. Never spend pending sales. Recheck at fill. Demonstrate release after cancellation and recovery. |
| Q-019 | [SCRUM-68](https://parameswara-vangala.atlassian.net/browse/SCRUM-68) | Resolve competing strategies for each paper account. After Q-008 and Q-009. Reuse SCRUM-22 and SCRUM-28. | Compare eligible top-five lists by account style. Reject expired, conflicting or incomparable evidence. Demonstrate abstention, deterministic ties and no cross-style orders. |
| Q-010 / Q-011 | [SCRUM-69](https://parameswara-vangala.atlassian.net/browse/SCRUM-69) | Protect autonomous positions and reconcile intraday exits. After Q-008 and Q-009. Reuse SCRUM-60 and SCRUM-62. | Prove stop and target idempotency, stale tick handling, restart recovery, missing price alerts and exchange-calendar square-off. No fabricated fills or silent overnight exposure. |
| Q-012 / Q-014 | [SCRUM-70](https://parameswara-vangala.atlassian.net/browse/SCRUM-70) | Verify opt-in autonomous paper execution in shadow mode. After Q-005 through Q-011 and Q-019. Coordinate SCRUM-25 and SCRUM-31. | Demonstrate isolated swing and intraday accounts, master and account vetoes, restart and reconciliation. Compare with baseline before activation. Keep all new execution off. Separate synthetic, replay and runtime evidence. |
| Q-021 | [SCRUM-71](https://parameswara-vangala.atlassian.net/browse/SCRUM-71) | Evaluate qualified events against open paper positions. P1 after Q-010 and qualified sources. Reuse existing event trace. | Test late, duplicate, conflicting and unverified events. Trace publication through ingestion, classification, decision and simulated fill. Never authorise entry from unverified news. |

## Boundaries

- Use modular Java services in AuraTrade, the existing paper broker, transaction model, audit and clock. Reuse the current strategy publishers, risk evidence, account controls, feed and journal. No second broker or parallel ledger. Keep V1 and manual workflows compatible. Migrations must be additive and reversible where possible.
- No live brokerage, credentials, paid infrastructure or model spending. No LLM in approval, risk or execution. An explanation cannot authorise a trade. Default off globally and per account. Preserve legacy policies until explicit migration. Account style, entry policy, ownership and both switches remain authoritative. Fail closed on ambiguity. Demonstrate account isolation.
- Omega supplies independently validated, versioned evidence only. A signed release proves origin, not efficacy. Synthetic handoffs and recommendation previews cannot create orders. No access to sealed evaluation data, future information or unapproved research windows. No self-modifying thresholds, weights or strategy promotion.

## Audit and first implementation

Inspect PaperTradingService, PaperTradingJob, PaperSessionFills, PaperRepository, AccountExecutionPolicy, AutonomySwitches, RecommendationDecisionPreview and RecommendationRiskEvidence. Trace their callers, writers and migrations, plus ranking, regime, news, valuation, Omega, UI and tests. Report reusable, partial, missing, unsafe and duplicated capabilities with file and method references. Distinguish merged code, open PRs and runtime evidence. Check OM-27 scope guards before changing any writer.

Treat the earlier allocation patch as an unverified proposal. All requirements are here even without the ZIP. Reproduce failures first. Exercise a deadline crossed while waiting on a lock. Read decision time after acquiring locks and revalidate before the write. Preserve explicit manual limit rules. Review lock order across approval, lifecycle, policy, fill and revocation. Test both winner orders, retries and restarts on PostgreSQL. Measure switch latency against the accepted requirement. Never infer acceptance from isolated arithmetic tests.

## Decision contract

Build a point-in-time snapshot from account, positions, reservations, open orders, strategy runs, regime, events, feed health and clock. Separate scoring, allocation, independent risk veto, order intent and execution. Read-only shadow decisions must have no order side effects.

Persist BUY, WAIT, REJECT, HOLD, REDUCE, EXIT, NO_TRADE or BLOCKED. WAIT requires a recheck condition and expiry. REJECT describes an unsuitable candidate. BLOCKED names a mandatory failed control. NO_TRADE explains why the account abstained. Keep a per-candidate record even when no order results.

Record decision and correlation IDs, account/style, instrument, timestamps and expiry, evidence references and as-of times, strategy/run/version, policy version, regime, alternatives, source, entry, stop, target, costs, risk/reward, proposed and allowed quantity, exposure before/after, reason codes with observed and required values, and linked intent/order/fill/outcome events. Preserve original snapshots. Stable ordering and pinned inputs must reproduce the same decision. Enforce database uniqueness for retries across workers and restarts. Reject expired, revised, revoked or stale intents before execution.

## Selection and allocation

Separate manual and autonomous modes from swing and intraday styles. Restrict each account to matching allowlisted evidence. Each eligible strategy publishes up to five qualified setups, fewer when appropriate. Keep individual rankings. Deduplicate instruments and resolve contradictions explicitly. Compare only calibrated, compatible evidence using net expectancy, downside, liquidity, volatility, regime, correlation, concentration, events and freshness. Record rejected alternatives and cash as an option. Never treat raw scores as probabilities. Use approved versioned parameters and deterministic tie breaks.

Process protective exits independently of entry ranking availability. Under consistent locks, reserve pending purchases, slots, fees, slippage and risk across manual and automatic writers. Never credit unfilled sells. Reject missing commitments, duplicate exposure and invalid stops. Size within cash, risk and position limits, never above proposed size. Reduce only when authorised. Recheck price gaps, costs, risk and remaining authority at fill. Reconcile partial fills, cancellation, expiry, failure and restart. Avoid unbounded reads. Test contention, duplicate callbacks and stale ticks.

## Risk and positions

The independent veto checks per-trade risk, daily loss, drawdown, instrument and sector caps, correlation, liquidity, volatility, consecutive losses, cooldowns, event risk and data quality. Implement NORMAL, CAUTIOUS, DEFENSIVE, ENTRY_PAUSED, EXIT_ONLY and EMERGENCY_STOP. Document thresholds, precedence, recovery authority and audit transitions before enabling any state. Entry restrictions must preserve authorised protective handling. A hard revocation must never be bypassed. Escalate remaining exposure visibly.

Monitor stops, trailing stops, targets, permitted partial exits, time, thesis invalidation, regime or sector deterioration, liquidity and adverse events. Never silently widen stops. Handle simultaneous triggers and gaps conservatively. Require fresh ordered provider-matched observations. Use the exchange calendar for intraday cutoffs and special sessions. Missing prices or failed square-off require an unresolved-exposure alert and reconciliation, never a fictitious fill.

## Events, outcomes and interface

Q-021 covers results, exchange notices, corporate actions, RBI, SEBI, policy, sector, global and company events. Preserve source, publication, ingestion, qualification, classification, decision and fill times. Measure stage latency. Retain confidence evidence, deduplicate, handle corrections and gate stale or unverified sources.

Q-022 and Q-023 reuse SCRUM-24 through SCRUM-30. Measure accepted, rejected, skipped and expired cases using predefined horizons and executable price assumptions. Keep hypothetical outcomes separate from actual paper fills. Track net P&L, adverse and favourable excursion, timing, missed opportunities, avoided losses, calibration, attribution and costs. Submit permission-controlled feedback to Omega. Require independent validation, holdout discipline and explicit promotion before policy changes.

Q-020 extends SCRUM-32 and reuses SCRUM-61 and SCRUM-64. Add /v2/autonomous-agent with overview, decisions, strategy evidence, candidate comparison, positions, risk, timeline, learning and configuration. Show state, available versus committed capital, freshness, exact rejection thresholds, next recheck, baseline and account controls. Use backend data, accessible mobile layouts and labelled fixtures only. Verify permissions, empty and degraded states, browser flows and audit links.

## Evaluation and release

Reuse SCRUM-31 and Q-025 for authorised point-in-time replay. Use isolated ₹10 lakh virtual accounts for legacy, V2 swing, V2 intraday, conservative, passive benchmark and shadow policies. Compare like styles on identical eligible sessions, universe, costs and information. Use historical membership, corporate actions, regime and event timestamps. Isolate the virtual clock from live ingestion. Cover bull, bear, sideways, crashes, high volatility, sector rotation, missing data, gaps, outages and restarts. Report coverage gaps, net returns, drawdown, expectancy, turnover, risk-adjusted results and operational failures. No claims from synthetic evidence.

Q-012 implements disabled wiring. Q-014 verifies that wiring using isolated tests. Neither grants activation. Before any opt-in require independent review, replay, baseline comparison, shadow evidence, verified feeds, explicit owner authorisation and tested rollback. If replay remains deferred, activation remains blocked. Roll back by stopping new intents, reconciling pending exposure and restoring the prior approved policy without deleting history.

Every PR needs scope, changed files, acceptance mapping, before/after evidence, test commands and actual results, CI for the submitted commit, limitations, rollback and next queue ID. Include unit, integration, concurrency, regression and browser checks where relevant. Keep code review in GitHub, story clarifications in Jira and accepted architecture decisions in Confluence.
