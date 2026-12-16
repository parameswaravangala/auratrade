# Runbook: Omega signed offline handoff (OM-36)

Status: **disabled by default**. Keep `auratrade.omega.handoff.enabled=false` until every item under
"Deployment evidence" is recorded and the cross-repository smoke test is pinned (A6, not delivered).

## What it does

AuraTrade writes an Ed25519-signed request file into the inbox and reads status, heartbeat and result
files from the outbox. There is no network call to Omega. The research runner is a separate process
under its own principal. It is not evidence of research validity: results carry the label
`SYNTHETIC / NOT SCIENTIFICALLY VALIDATED` and evaluator status `NOT_RUN`.

## Decision and capacity policy

- **Result window.** A result is acceptable only if its signed `at` lies between the request's
  creation and the decision deadline (expiry plus 60 s clock skew).
- **First observation wins.** The first observation that finds a valid result in that window accepts
  it, even after the deadline, if no timeout was recorded earlier. The first observation after the
  deadline that finds no valid result records a timeout. Arrival and observation order therefore
  decide the outcome. This is an explicit bounded-demo choice, not a deterministic deadline.
- **Once decided** the outcome, its envelope SHA-256 and its signed time are written once and never
  change.
- **Capacity.** A run counts toward the queue limit through its grace window (until expiry plus the
  skew). A run that is decided later than that is no longer counted, so capacity is an admission
  bound, not a guarantee of execution.
- **Trusted release time.** The release adapter stamps its own release time. The worker-supplied
  timestamp is not trusted for acceptance: this is part of the A6 release adapter, not yet built.

## Deployment evidence (required before enabling)

Not yet provided. Each item needs a record in this runbook or in the deployment ticket.

1. The AuraTrade service principal, the research runner principal and the release-key owner are
   distinct.
2. The inbox is writable by AuraTrade only and is not writable by the runner; the release public key
   is owned by a principal that the runner cannot write.
3. Every folder above the inbox, outbox and key paths is owned by a trusted principal, or is a sticky
   folder whose entries are owned by the AuraTrade principal. The check in the service verifies mode
   bits only, not owners.
4. The inbox and outbox are on mounts that are isolated from the runner's writes, or the runner mounts
   the outbox read-only from its side. The check does not verify mounts.
5. Residual risk: a folder replaced between the configuration check and a read is not detected by
   the service. The mitigation is items 1 to 4.

## Verification

- `./mvnw verify` runs the Omega unit and integration tests. The permission checks require a POSIX
  host; on Windows the configuration fails closed by design.
- Cross-repository smoke test: not yet pinned to an exact runner commit (A6).
