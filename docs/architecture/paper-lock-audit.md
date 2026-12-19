# SCRUM-65 · Paper trader capability and lock audit

20 December 2026 IST · Q-027 / Q-007 · Verification open

The first reproducible failure is a late decision. On main cf221ef, a worker read the time 30 seconds before the deadline, waited behind the account row and still approved at 09:15 IST. The local fix locks the order after the account, checks its current status and samples the clock immediately before the conditional update. Explicit manual limits retain their regular-session exception. Automatic decisions cannot use that exception. No schema, policy, schedule or activation changes.

## Evidence boundaries

- Main [CI 50334136847](https://github.com/parameswaravangala/auratrade/actions/runs/50334136847) passed. [#203](https://github.com/parameswaravangala/auratrade/pull/203) and [#237](https://github.com/parameswaravangala/auratrade/pull/237) merged on December 9 and 16. The old queue row still referred to a draft. The original fences and switch tests are present on main.
- V2 instructions, specification and queue came from b676b1d. [SCRUM-65](https://parameswara-vangala.atlassian.net/browse/SCRUM-65) requires PostgreSQL verification and evidence before Q-008.
- [#257](https://github.com/parameswaravangala/auratrade/pull/257) at ba197aa is separate pending work. It adds eligibility, revocation and identity migrations V85–87, scope checks before and under the account lock, provider mapping checks and scoped job restrictions. It also changes the test fixtures. Keep its guards when reconciling the two changes. Pass fresh time to its final scope check after any order wait. Recheck fixture eligibility and truncation on the merged schema. No combined build is claimed.

## Capability matrix

Java names below refer to files under src/main/java/com/auratrade, primarily paperbroker. UI paths start at ui/src. V numbers identify Flyway migrations.

| Area | Evidence on main | Assessment and next check |
| --- | --- | --- |
| Manual and bulk decisions | features/paper/ApprovalQueue.tsx, api/PaperTradingController calls to PaperTradingService.decide, placeManualBuy, decideAll, autoApprove, PaperRepository.decide, V9–10 | Reuse the common conditional transition and audit. Unsafe pre-lock timestamp reproduced. Manual insertion precedes the account lock, so stress concurrent foreign-key lock upgrades separately. |
| Account policy and closure | AccountExecutionPolicy.change, AccountLifecycle.change, leaveActive and closeIfDone, V31–32 and V63 | Policy change locks the account and checks pending work. Lifecycle locks the account, disables autonomy and withdraws open buys. Preserve manual workflows and account ownership. Test concurrent policy edits and pause separately. |
| Switches | platform/autonomy/AutonomySwitches.setMaster, setAccount, lockMasterForDecision and withdrawAutomaticApprovals, V27 | Enabling takes master then account. Platform disable serializes enabled accounts in ID order. Account disable enters at account and does not request master. Automatic approval takes shared master then account and reads the account switch there. Switch-off can wait for in-flight work. |
| Session and EOD fills | PaperSessionFills.onTick and fillApproved, PaperTradingService.fillDuringSession, fillStrategyExits, processInTx, bookFill, V45 and V65 | Reuse the ledger and authorization. Session and EOD duplicate eligibility checks. Session entry tests time before locking and separately rechecks tick freshness. Verify session-close contention and both master-off outcomes before extending. |
| Ranking and exits | PaperTradingJob.execute, PaperTradingService.waitingForRadar, processInTx, applyStrategyExits, RadarEntries.top, V23 | Unsafe scheduling gap. For an entry-eligible legacy Radar account with no ranking, execute adds the account to waiting and continues before process. Later dates also skip it. The internal no-entry fallback cannot protect this path. PR #257 counts waiting days but retains the skip. Q-028 needs independent protective progress without duplicate processing. |
| Recommendations and risk | RecommendationDecisionPreview.evaluate and classify, RecommendationRiskEvidence.check and minuteBlocker, PaperPlanSelection.maxShares | Partial. Reuse preview and feed vetoes. No complete durable V2 decision history, account-level reservation across all pending orders or calibrated cross-style comparison established. Q-008, Q-009 and Q-019 remain gated. |
| Regime, news and valuation | intelligence/RecommendationRegimeWarningRuntime.reconcile, api/IntelligenceTraceController.detail, PaperLiveValuationService.value and history | Reusable warnings, traces and marks. Position-specific qualified event actions and reproducible outcome attribution remain unverified. |
| Research and UI | omegabridge/OmegaHandoffService.submit and its synthetic label, ApprovalQueue.tsx | Keep synthetic research and customer simulation outside order authority. Existing approval UI covers human actions. V2 decision inspection, replay and shadow acceptance are outstanding. |

## Verification and release


The original PaperDecisionLockIT account-lock case failed on cf221ef because no exception was thrown. After the change, Maven on Windows with Java 25 and disposable pgvector PostgreSQL 17 passed 36 targeted unit tests and 53 integration tests with zero failures, errors or skips. Spotless passed. Reproduce from the repository root with Docker running.

```powershell
mvn -B test "-Dtest=Paper*Test,Recommendation*Test" failsafe:integration-test failsafe:verify "-Dit.test=PaperDecisionLockIT,PaperTradingServiceIT,AutonomyRaceIT"
mvn -B spotless:check
```

PaperDecisionLockIT (11) uses pg_blocking_pids for the exact waiter and holder. It covers account and order waits across the cutoff, concurrent approvals and retry, closure versus approval, account revocation versus approval and fill in both orders, the explicit manual limit timestamp and the automatic limit veto. PaperTradingServiceIT (37) and AutonomyRaceIT (5) cover existing workflows and master fencing. All evidence is synthetic. Rebuilding the service with the same database tests persisted state but does not exercise a process or database restart.

Next, reconcile #257 before opening a PR. Verify a full restart, master-off versus actual fill and approval, pause and holder handover, lock ordering across remaining writers, and measured stop latency against an approved bound. No numeric bound was found in SCRUM-65 or the transaction-guards runbook. Verify Q-028 with an open position and missing ranking. No full verify, browser run, exact-commit CI, feed acceptance or activation is claimed. Keep Q-008 gated.

Rollback by reverting the decision change and its tests before release, retaining evidence and leaving autonomy disabled. No data migration is needed. Reverting restores the original deadline risk.
