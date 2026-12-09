# Q-007 — Transactional autonomy guards (first slice)

This stacked change targets the verified Q-004 review branch. Automatic approval now checks the
master and account switches under database locks, checks the account lifecycle and entry policy,
and rejects a stale caller's approval after switch-off. Both session and EOD fills revalidate
automatic authorization; explicit manual approvals retain the existing semantics.

Master row shared lock precedes account row lock for automatic decisions, enabling autonomy, and
fill transactions. Account disable locks only the account row, so lifecycle transitions that
already hold that row do not request the master lock in reverse order. Platform-off's existing
exclusive master update and transactional reaction remain intact. Account-off withdraws its
unfilled automatic approvals and audits each change. No real-money execution.

Trade-off: master-off waits for a fill or EOD account-processing transaction that already owns the
shared fence. This defines the transactional ordering; it is not a guaranteed instantaneous kill.
Remaining Q-007 acceptance includes deterministic concurrent transaction tests, lifecycle/holder
handover lock-order audit, bounded master-stop latency and review of all automated entry paths.
Do not activate the new recommendation execution path based on this first slice alone.
