# AuraTrade engineering execution queue

Owner directive, 2026-12-09: maintain one durable ordered queue; select the next eligible item
without waiting for another instruction. Preserve unfinished work and evidence across chats,
agents, branches and interruptions. This file is the active sequencing ledger; Jira remains
the work-item tracker, and docs/backlog.md remains the larger product backlog. Do not create a
second independent priority list. Existing Jira references are reused, not duplicated.

## Queue protocol

1. Read this file and the linked Jira/PR/CI evidence before choosing work. Refresh the branch
   head, check open PRs and avoid concurrent edits. On a ref conflict, reread before proceeding.
2. Resume an in-progress item or its failed acceptance check first. P0 build, data integrity,
   safety and production-readiness regressions take precedence over new features.
3. Otherwise choose the first READY item in the ordered table whose prerequisites are satisfied.
   Priority order P0, P1, P2; preserve relative order within a priority unless a written reason
   and dependency justify a change. User-requested priority is not silently downgraded.
4. Record newly discovered issues with a permanent Q ID, severity, prerequisites, evidence and
   acceptance criteria. Never drop or renumber a task. A true urgent blocker can preempt work;
   record the reason and keep the interrupted item with its original state.
5. One implementation item at a time by default. Mark IN_PROGRESS before starting substantive
   changes; use the same commit for code, tests and queue progress where practicable. Once code is
   committed mark VERIFYING, not DONE. If CI is running, inspect other independent READY work
   without pushing changes that repeatedly cancel active CI. If CI fails, fix the actual failure.
6. After each checkpoint, immediately reread and pick the next safe eligible task in the same
   execution run; do not stop merely because one item was committed. While CI runs, perform
   independent verification or nonconflicting work without cancelling active CI. Stop only when
   no actionable work remains, external blockers prevent safe progress, or actual execution/tool
   limits require a checkpoint. The hourly worker is a recovery mechanism, not a per-item limit.
7. DONE requires acceptance criteria, passing required CI on the exact relevant head, runtime
   evidence where needed, and merge/acceptance as appropriate. Record commit, PR, CI run and
   test evidence. Never equate a commit or a synthetic browser run with live-feed acceptance.
8. BLOCKED requires a concrete external dependency, an unblock condition and the next independent
   ready item. WAITING_CI is not DONE. DEFERRED preserves work outside the current delivery scope.
   Recheck blockers at each execution cycle. Do not ask the owner to select the next normal item.
9. Keep a dated append-only progress log below. Write one concise report per meaningful cycle:
   completed evidence, active item, blocker, next ID. Keep existing tasks even if they are obsolete;
   supersede only with an explicit replacement reference.
10. Keep recommendation publication research-only, use existing paper broker and explicit controls;
   never enable real-money trading, spend money, bypass branch protection, delete market data,
   force-push, or mark incomplete exchange-calendar coverage as verified.
11. Automated workers may inspect, implement, test, update the queue and commit to a review branch
    using normal repository governance. Do not merge or activate trading without required approvals.
    If another agent is working, do not take over its item without a verified handoff.

## Active execution order

Baseline: PR #196 (AT-18-recommendation-policy); separate redesign PR #197. Latest inspected
CI run 48196538653 and browser run 48196538610 passed on aeebedd. Calendar remains
2018–2026. All below remain open unless independently verified. Q IDs are stable.

| ID | Priority | State | Work / source | Prerequisite or blocker | Acceptance gate |
| --- | --- | --- | --- | --- | --- |
| Q-001 | P0 | DONE | Restore PR #196 green CI | aeebedd; CI 48196538653 and browser 48196538610 passed | CI restoration only; PR merge and feature acceptance tracked separately |
| Q-002 | P0 | DONE | Regime historical lookback (f1e9842; V64 persistence fix) | df20ce0: CI 48200260267; browser 48200260243; boundary integration test passed; PR #196 merge pending separately | Boundary and missing candle/calendar integration tests; no guessed days; explicit UNKNOWN |
| Q-003 | P0 | BLOCKED | Extend verified NSE calendar through 2014 (B-026, 9293adb) | Draft PR #198; official full 2014–17 session export and amendments unavailable; original 2014 election circular access failed; retry when evidence available; no guessed COVERS | Reconcile 2014–17 circulars/amendments/special sessions and actual sessions; verify counts and activate only confirmed years |
| Q-004 | P0 | VERIFYING | Account style and recommendation preview (c5cfbbc; AT-13) | PR #199 c5261f4: CI 48204655580 and browser 48204655670 passed including AccountAccessIT; technical acceptance verified, integration/review pending | Policy migration, authorization, legacy compatibility, immutable candidate lineage, no preview orders; integration tests |
| Q-005 | P0 | VERIFYING | Verify automatic 1-minute candle recovery (AT-29) | Draft PR #201 8c35181: CI 48204747136 and browser 48204747101 passed; durable overnight recovery, source precedence and provider acceptance pending | Detect gaps, bounded recovery, deduplication, restart and outage tests |
| Q-006 | P0 | VERIFYING | Verify automatic EOD candle recovery (AT-33; V62) | Draft PR #202 056bda4: application and browser checks passed; Docker dependency download failed, rerun requested; automatic repair scheduler pending | Confirm history provenance, partial/missing sessions, bounded catch-up; migration performance evidence |
| Q-007 | P0 | VERIFYING | Approval/pause/close and kill-switch races (AT-19) | PRs #203 and #237 merged. [SCRUM-65 evidence](architecture/paper-lock-audit.md). Restart, master-stop bound and CI remain open | Atomic account/approval/fill checks; no new risk after shutdown; concurrent integration tests |
| Q-027 | P0 | VERIFYING | Agent V2 capability and safety audit (SCRUM-65) | Read-only alongside Q-007 verification | Map main and PR changes, reconcile Q-007 evidence and document gaps before Q-008. No activation. |
| Q-028 | P0 | READY | Protective processing when Radar rankings are missing | Q-027 finding in PaperTradingJob.execute. Reconcile #257 first | With open exposure and no ranking, process exits once, suppress entries and verify retries and later ranking arrival |
| Q-008 | P0 | READY | Recommendation-to-paper-order intent and immutable lineage (AT-13) | Q-004, Q-007, Q-027 | Pin revision and strategy; recheck expiry, session, triggers, warnings; idempotent intent, no active execution yet |
| Q-009 | P0 | READY | Capital allocation and portfolio risk | Q-008 | Cash and risk reservation, exposure, drawdown and duplicate checks; concurrency and cost/gap tests |
| Q-019 | P0 | READY | Multi-strategy selection and conflict resolution | Q-008, Q-009 | Explicit versioned allowlist; independent top fives; no score-as-probability; evidence-based ranking and duplicate conflict tests |
| Q-010 | P0 | READY | Real-time protective stop and target management | Q-008, Q-009 | Fresh tick guards, stop/target and gap behavior, restart recovery, no duplicate fills |
| Q-011 | P0 | READY | Intraday mandatory square-off | Q-010 | No silent overnight carry; expiry/session-end and stale-feed escalation tests |
| Q-012 | P0 | READY | Paper-only autonomous execution activation | Q-005–Q-011, Q-019; verified current data | Explicit opt-in, strategy allowlist, regime and account policy, fill-time revalidation; switches fail closed |
| Q-013 | P0 | BLOCKED | Founder Upstox live feed and persistence acceptance (AT-12) | Owner runtime access and provider credentials | Actual timestamped NIFTY 500 live data and durable recovery evidence; no secrets in logs |
| Q-014 | P0 | READY | End-to-end recommendation, alert, warning, lifecycle and autonomous paper acceptance (AT-25, AT-26, AT-28, AT-32) | Q-012; Q-013 for live acceptance | Browser, backend and restart tests for both styles, accepted/rejected decisions, exits, reconciliation and audit; live versus synthetic evidence separated |
| Q-015 | P1 | VERIFYING | Current vs historical regime jobs (494f423) | Q-001, Q-002 | Independent cursors, latest-first readiness, shared lease, failure isolation and restart test |
| Q-016 | P1 | BLOCKED | Official NSE 2027 calendar (SCRUM-9) | Official equity circular not verified | Verify source, amendments and special sessions; load and test 2027; no estimates |
| Q-017 | P1 | READY | Automatic calendar maintenance (9293adb) | Q-003; Q-016 only for 2027 activation | Daily expiry warning, official publication monitoring, verified ingestion/review workflow; distinguish missing coverage |
| Q-018 | P1 | VERIFYING | Calendar health and Operations Center redesign (0395643, PR #197, AT-11) | Q-001; reconcile PR #197 without losing calendar panel | UI and desktop browser acceptance; data source and affected jobs visible; no fake data |
| Q-020 | P1 | READY | Autonomous trading UI and account controls | Q-004, Q-008 | Clear style, mode, decision evidence, pending intents and risk; accessible V2 browser validation |
| Q-021 | P1 | READY | News-driven position management | Q-010; validated source evidence (AT-15) | Stale/unverified news cannot cause execution; warning, decision attribution and escalation tests |
| Q-022 | P1 | READY | Daily decision and performance evaluation | Q-014 | Journal of decisions, skipped opportunities, costs, realised outcomes and attribution |
| Q-023 | P1 | READY | Feedback learning and controlled strategy optimization | Q-022 | Holdout/replay evaluation, auditable versioning and explicit policy review; no self-promotion into execution |
| Q-024 | P2 | DEFERRED | Provider-agnostic real-money broker readiness | Separate owner authorization after paper validation | Separate design, compliance and safety review; no live order activation in current phase |
| Q-025 | P0 | DEFERRED | Historical simulation and missed-opportunity evaluation (AT-16) | Owner previously prioritized actual end-to-end implementation; resume after Q-014 or explicit change | Preserve virtual clock, historical NIFTY 500 membership, regime, corporate actions, historical news/events, unified pipeline, full-market replay, performance evaluation; inspect already-built slices |

| Q-026 | P0 | VERIFYING | Event-driven engineering orchestration | Draft PR #200 (1c1c451), nine dispatcher tests passed; default-branch merge and Work event subscription/test pending | Trusted workflow_run dispatcher on default branch; stale SHA and duplicate event rejection; failure evidence; actual ChatGPT Work event wake-up test; hourly fallback retained |

Notes: Q-003 can be worked independently when source evidence is available. Q-015 is P1 by
owner instruction; if a current-readiness regression is found, record a distinct P0 blocker.
READY with unmet prerequisites is not selectable. VERIFYING with unmet prerequisites is
waiting, not done. Q-014 synthetic acceptance can be completed before Q-013, but live acceptance
remains blocked. Calendar publication watch is already scheduled separately.

## Autonomous paper trader V2

[Specification and acceptance criteria](architecture/autonomous-trading-agent-v2.md). Q-027 audits the implementation before new execution work. Continue outstanding Q-007 verification. Q-012 covers disabled wiring only. Q-014 covers isolated acceptance. Q-025 replay and independent shadow validation remain mandatory before activation even if deferred.

- Q-027 / Q-007 · [SCRUM-65](https://parameswara-vangala.atlassian.net/browse/SCRUM-65) · Audit autonomous paper decisions and verify lock safety
- Q-008 · [SCRUM-66](https://parameswara-vangala.atlassian.net/browse/SCRUM-66) · Record independent paper decisions and immutable order intent
- Q-009 · [SCRUM-67](https://parameswara-vangala.atlassian.net/browse/SCRUM-67) · Reserve paper capital and veto portfolio risk violations
- Q-019 · [SCRUM-68](https://parameswara-vangala.atlassian.net/browse/SCRUM-68) · Resolve competing strategies for each paper account
- Q-010 / Q-011 · [SCRUM-69](https://parameswara-vangala.atlassian.net/browse/SCRUM-69) · Protect autonomous positions and reconcile intraday exits
- Q-012 / Q-014 · [SCRUM-70](https://parameswara-vangala.atlassian.net/browse/SCRUM-70) · Verify opt-in autonomous paper execution in shadow mode
- Q-021 · [SCRUM-71](https://parameswara-vangala.atlassian.net/browse/SCRUM-71) · Evaluate qualified events against open paper positions
- Q-020 · SCRUM-32 · V2 command center
- Q-022 / Q-023 · SCRUM-24 through SCRUM-30 · outcomes and controlled learning
- Q-025 · SCRUM-31 · point-in-time comparison

## Existing Jira portfolio (preserved, not replaced)

[Open AT issues ordered by priority and rank](https://parameswara-vangala.atlassian.net/issues?jql=project%20%3D%20AT%20AND%20statusCategory%20!%3D%20Done%20ORDER%20BY%20priority%20DESC%2C%20Rank%20ASC).
Existing P0 gate reviews AT-21, AT-23, AT-25, AT-26 remain open; reconcile them with actual
acceptance evidence instead of declaring them complete. Other open stories: AT-1, AT-2, AT-3,
AT-4, AT-5, AT-6, AT-7, AT-8, AT-9, AT-10, AT-11, AT-14, AT-15, AT-17, AT-18, AT-20,
AT-22, AT-24, AT-27, AT-28, AT-30, AT-31, AT-32. These retain their Jira priorities and
are not silently discarded; reconcile detailed scope and dependencies before promoting to
the active queue. See docs/backlog.md and the Phase 0 backlog reconciliation for older B/SCRUM
items. Preserve the owner's separate simulation scope and V2-only development rule.

## Progress log

- 2026-12-09: Queue initialized from current roadmap, open Jira AT issues and PR evidence.
  Q-001 selected first. Exact Spotless diff from run 48194791139 applied to three files;
  new CI is required. Browser success on the previous head does not prove new regression tests.
  Q-002, Q-004, Q-015 and Q-018 retain committed-but-unverified status.

- 2026-12-09 05:59 IST: Q-001 engineering cycle. [CI 48195989737](https://github.com/parameswaravangala/auratrade/actions/runs/48195989737) passed formatting, 661 unit tests, frontend, Docker, security and dependency review. Integration suite: 222 tests, 29 setup errors, 1 skipped; all errors came from PaperTradingServiceIT truncating paper_account without its new V63 dependent table. Corrected the explicit disposable test fixture cleanup list; production constraints and data unchanged. RegimeLookbackTest (5), RegimeJobPlanningTest (5), RecommendationDecisionPreviewTest (3), OperationsServiceIT (1) and CandleIngestionServiceIT (6) passed on that head. [Browser 48195989739](https://github.com/parameswaravangala/auratrade/actions/runs/48195989739) passed. Q-001 remains VERIFYING until full CI passes on the repair. Next eligible verification after Q-001: Q-002; Q-003 remains next historical-calendar implementation. No task removed or marked DONE prematurely.

- 2026-12-09: Q-001 completed: [CI 48196538653](https://github.com/parameswaravangala/auratrade/actions/runs/48196538653) and [browser 48196538610](https://github.com/parameswaravangala/auratrade/actions/runs/48196538610) passed on aeebedd. Immediately selected Q-002. Review found V35's completeness constraint rejects a calendar-blocked UNKNOWN when all known-session candles are present. V64 permits explicitly marked calendar-blocked UNKNOWN snapshots with complete=false while preserving normal checks. Added PostgreSQL service integration coverage using synthetic candles. Q-002 remains VERIFYING; do not mark it complete before new CI and acceptance evidence. Continue independent Q-003 source reconciliation if CI is pending. Worker policy now drains eligible items within each run; hourly schedule is fallback only.

- 2026-12-09: Q-002 verification cycle: CI 48197442852 failed only Spotless on RegimeCalendarBoundaryIT; browser 48197442825, frontend, Docker and security passed. Applied the exact formatter diff without modifying assertions or production migration. Q-002 stays VERIFYING. Continue Q-003 source reconciliation independently; do not cancel active CI.

- 2026-12-09: Continued Q-003 independently during Q-002 CI: draft [PR #198](https://github.com/parameswaravangala/auratrade/pull/198), commit deb30aa7, adds historical NIFTY CSV reconciliation and three 2014 candidate exceptions (special trading 22 March; election closures 24 April and 15 October). Full official session export and original amendment evidence still required, no COVERS activated. See AT-32 comments 10222/10223. Q-002 CI 48198245614 then failed one integration test on unsupported direct Instant JDBC binding in RegimeSnapshotRepository.insert. Changed binding to null-safe java.sql.Timestamp as used for computed_at; full verification required. Browser and all other CI jobs passed. Retain Q-002 VERIFYING and Q-003 open; do not mark either DONE.

- 2026-12-09: Q-002 CI 48198764106 failed Spotless on the null-safe timestamp binding line; exact formatter change applied, browser 48198764081 passed. Q-004 independent test PR #199 linked. Owner requests event-driven engineering continuation; Q-026 added as P0 infrastructure work, independently of existing queue items. No task removed or declared done without evidence.

- 2026-12-09: Q-002 technical acceptance passed on df20ce0: [CI 48200260267](https://github.com/parameswaravangala/auratrade/actions/runs/48200260267) (661 unit tests passed; 223 integration tests, zero errors/failures, one skipped; RegimeCalendarBoundaryIT passed) and browser 48200260243 passed. Marked Q-002 DONE for its verified implementation scope; PR #196 merge is separately outstanding. Q-026 independent [draft PR #200](https://github.com/parameswaravangala/auratrade/pull/200), commit 1c1c451, adds a label-gated, metadata-only CI completion dispatcher and runbook. [Dispatcher tests 48201129767](https://github.com/parameswaravangala/auratrade/actions/runs/48201129767) passed all 9; dispatch job skipped on PR by design. Full PR CI, default-branch installation and actual Work wake-up remain required. Event-source configuration action unavailable in this conversation (404); do not claim event subscription established. Hourly fallback retained. Q-003 source reconciliation and Q-004 tests remain open; continue existing queue.

- 2026-12-09: Base PR #196 at fb4f3f8 remains green (CI 48201264043, browser 48201264180). Q-003 historical evidence remains incomplete: official index report selector identified at https://www.niftyindices.com/reports/historical-data; original 2014 October election circular CMTR27792 could not be retrieved; no verified historical coverage added. Q-004 PR #199 at cab4764 passed CI 48201323799 (661 unit tests; 226 integration tests, zero failures/errors, one skipped) and browser 48201323786; keep authorization and review open. Q-005 review found unordered retries, acknowledgment race, any-nonempty-response false success and separate data/quality writes. [Draft PR #201](https://github.com/parameswaravangala/auratrade/pull/201) commit 1d42353 addresses these for regular current sessions with five regression tests; CI pending. Durable per-session/restart and overnight repair, source precedence, sparse/no-trade evidence, special sessions and actual provider acceptance remain Q-005 scope. Continue Q-006 independently; no live account activation.

- 2026-12-09: Q-006 [draft PR #202](https://github.com/parameswaravangala/auratrade/pull/202), commit 056bda4, implements first EOD integrity slice and three PostgreSQL regression tests: missing latest-session bars are counted as failed, empty verified single-day corrections retry, provisional rows cannot overwrite confirmed history. CI 48204516819 and browser 48204516863 in progress at checkpoint. AT-33 comment 10225 records scope and remaining bounded independent automatic repair. Q-004 c5261f4 adds real HTTP owner-only policy/preview test, including blocked busy account; CI 48204655580 pending. Q-005 CI 48204164079 failed formatting only, browser passed; exact formatting patched in 8c35181. Main review branch 037ae18 CI 48204246688 and browser 48204246518 passed. Q-003 remains blocked on official full-year evidence, do not activate estimates. Q-004/Q-005/Q-006 remain VERIFYING, with further implementation required in Q-005/Q-006. Next cycle recheck those PRs and close Q-004 acceptance before Q-007; continue bounded data-repair improvements without bypassing dependencies.

- 2026-12-09: Product review branch d250154 green (CI 48204821164, browser 48204821233). Q-004 PR #199 c5261f4: CI 48204655580, browser 48204655670 passed; 661 unit and 227 integration tests, zero failures/errors, one integration skip, all five AccountAccessIT passed. Technical authorization/policy/preview acceptance verified; merge/review remains. Q-005 PR #201 8c35181 green (CI 48204747136, browser 48204747101); only first recovery integrity slice verified, durable overnight/restart repair remains. Q-006 PR #202 app checks and browser passed; Docker dependency:go-offline step failed; requested failed-job rerun 48204516819, in progress. Q-007 advanced against technically verified Q-004 in stacked [draft PR #203](https://github.com/parameswaravangala/auratrade/pull/203) commit 1082497: transactional approval and fill authorization fences, account switch-off withdrawal and audit, stale approval/fill regression tests. CI 48209029627, browser 48209029577 pending. Master-off waits for a transaction already holding the shared fence; true concurrent race tests, lock-order audit and stop latency remain open. No actual switch or trading settings changed. Recheck Q-004 review, Q-005/Q-006 remaining repairs and Q-007 CI; Q-008 stays gated on safety acceptance. No tasks dropped.

- 2026-12-12: SCRUM-61 activity and SCRUM-63 fixture repair are on verified main ad3a4b30 (CI 48932993920). SCRUM-62 advances the explicitly approved swing-plan portion of Q-010. Isolated checks passed for live entry, protective stop, partial target, completed-close invalidation and linked account activity. Q-008/Q-009 and Q-012 retain the broader recommendation intent, portfolio and automatic activation gates. [SCRUM-64](https://parameswara-vangala.atlassian.net/browse/SCRUM-64) tracks scheduler and feed health visibility for the activity timeline.

- 2026-12-12: SCRUM-62 shipped through PR #209 on d63a8816 (main CI 48960633404). The synthetic browser replay recorded 10 evaluations, two entries and a partial target followed by a protective stop. SCRUM-64 advances the Activity portion of Q-020 and Q-022 with account evaluation status, platform scheduler and feed health, durable transition history and linked order outcomes. Fifty local Java tests and 175 UI tests passed. Source qualification and autonomous recommendation activation remain separate.

- 2026-12-14: Q-007 acceptance advanced on branch `feat/q-007-concurrency-acceptance` from main 580522b8. PRs #199 (Q-004), #201 (Q-005), #202 (Q-006) and #203 (Q-007) are merged; those items stay VERIFYING because their own acceptance gaps are open (Q-005 durable overnight repair, Q-006 automatic repair scheduler, Q-007 stop latency and lock-order audit). New `AutonomyRaceIT` on real PostgreSQL: a decision holding the shared master fence blocks the platform switch-off until it commits, and competing account and master changes produce no deadlock and keep the invariant that an account is autonomous only while the master is on. Stop latency and a full lock-order audit remain open. Q-008 stays gated on Q-007 reaching DONE. Correction, same day: the entry above overstated the result. PR #237 CI 49248897547 failed on head 668a65d2 with a real PostgreSQL deadlock in AutonomyRaceIT (setAccount(false) against setMaster(false): lock-order inversion between the account row and its autonomy row). Fixed on this branch: the platform switch-off now locks the enabled accounts in id order before their autonomy rows, so every path orders master, then account, then autonomy rows and events. Deterministic regression platformOffWaitsForAnAccountLockWithoutDeadlockingAccountChanges proves the lock wait and both transactions succeed; the race tests use the wired bean and tolerate only the two documented refusals. Main merged at 6f6b3aef. Local ./mvnw verify on the merge: BUILD SUCCESS, 331 integration tests, 0 failures, 2 skipped. Q-007 stays VERIFYING. Still open: race tests through the paper approval and fill paths for both winner orders, stop-latency measurement against a stated threshold, and exact-head CI on the pushed commit. Q-008 stays gated.
- 2026-12-16: Q-007 PR #237 branch merged with main 6e3e7960 (clean, no conflicts). Independent review 7760806345 asked for an exact blocker/holder pair instead of any lock wait, latches released in finally, master restored to on in teardown, and persisted effects plus action-specific refusals asserted. `AutonomyRaceIT` (5 tests, real PostgreSQL): the switch-off wait is now matched to the holder backend through `pg_blocking_pids`; the lock-order regression asserts the holder's change persisted and no platform-off event for that account; new refusal tests cover enabling while the platform switch is off and enabling a PAUSED account. Without the lock-order fix the regression fails with `PessimisticLockingFailureException` (deadlock); with it, 5 of 5 pass. The earlier 'every path' lock-order claim was too broad and is corrected in code and here: only the platform switch-off and account enable/disable are checked. Local full `./mvnw verify` on this Windows host: 468 tests, 37 failures or errors, all in `OmegaHandoff*` tests that require POSIX file permissions (the handoff fails closed as NOT_CONFIGURED on Windows); main CI 49783854184 is green on the same code, so exact-head Linux CI is the evidence. Q-007 stays VERIFYING. Open: lock-order audit of other writers (AccountExecutionPolicy, PaperRepository, lifecycle paths), approval, fill and lifecycle winner-order tests, stop-latency threshold, exact-head CI. Q-008 stays gated.

- 2026-12-20 IST: Agent V2 scope recorded. Added Q-027 before Q-008 to audit existing writers. Promoted Q-019 to P0 before Q-010 for style-safe selection and Q-023 to P1 for controlled learning per V2 priorities. Existing verification and deferred replay remain open. SCRUM-65 through SCRUM-71 track added acceptance scope. Documentation only.
- 2026-12-20 IST: Q-027 and Q-007 / SCRUM-65 on cf221ef. [Audit and reproduction](architecture/paper-lock-audit.md). Reproduced and fixed late approval after a lock wait. 36 unit and 53 PostgreSQL tests plus Spotless passed locally. #257 still occupies the PR slot. Next reconcile its scope guards, finish Q-007 restart and latency checks and verify Q-028. Q-008 stays gated. No activation.
