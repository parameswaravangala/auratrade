# AuraTrade engineering instructions

Read [the execution queue](docs/execution-queue.md) before choosing work. Preserve its IDs, dependencies, progress log and verification rules. Check the latest main, open PRs, Jira and CI. Respect existing work and one open implementation PR at a time. Never force-push or bypass review.

For Autonomous Trading Agent V2 read [the specification](docs/architecture/autonomous-trading-agent-v2.md). Begin with Q-027 / SCRUM-65 and reconcile Q-007. The task concerns the paper trader. Keep customer simulation separate. Inspect pending changes including PR #257 if still open. Avoid overlapping writes. Work on an implementation branch based on current main with these instructions available.

When assigned implementation, complete the audit and proceed to the first eligible bounded fix with regression tests. Update the queue, record evidence and raise a reviewable PR when the slot is free. Continue eligible work under the queue protocol. Do not mark a ticket done solely because code exists. Keep PR feedback on GitHub and requirements in Jira. Update Confluence for accepted architecture changes.

Paper only. Preserve manual workflows, account isolation, risk vetoes, disabled defaults and research boundaries. No live orders, new spend, autonomous policy changes or activation. Report blockers and missing verification honestly.
