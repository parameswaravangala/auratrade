# Runbook: Omega signed offline handoff (OM-36)

Status: **disabled by default**. Keep `auratrade.omega.handoff.enabled=false` until every item under
"Deployment evidence" is recorded in the deployment ticket. A local, synthetic, pinned end-to-end run
exists (see "Local end-to-end"); it is not deployment evidence.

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
- **Trusted release time.** The Omega release adapter (Omega PR 21) stamps its own release time on
  results and statuses. The runner's heartbeat keeps the runner's own time. A release that lands after
  the decision deadline is refused by AuraTrade as after-deadline, which is intended.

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

## Local end-to-end (synthetic, reproducible)

`scripts/dev/omega-e2e.sh <omega-checkout> <evidence-dir>` runs the whole path on one machine with
Docker: AuraTrade (Java) writes a signed request, the isolated Omega runner computes the synthetic
power result, the trusted release adapter verifies and signs it, and AuraTrade reads it back through the
owner API. Run it from the AuraTrade checkout root. Prerequisites: Docker (Linux containers), Java 25,
and an Omega checkout. The script uses only generated secrets and keys, named Docker volumes with
fixed owners (AuraTrade 10020:10010, runner 10001, release adapter 10003:10010), and a disposable
PostgreSQL 17 with pgvector. It removes all of them on exit.

It checks, and fails on the first mismatch:

- a valid request reaches SUCCEEDED with `n` 25, engine `omega.feasibility.power.required_n`,
  evaluator `NOT_RUN` and the synthetic label; the ledger row is TERMINAL and verified; the submission
  is audited;
- anonymous requests are refused (GET 401, POST 403: the CSRF filter answers first), and an account user
  gets 403 on health, status and submit;
- the runner cannot see the release key and cannot write its inbox; AuraTrade cannot see the release key
  and cannot write the release outbox;
- a released file forged with an untrusted key is refused as INVALID / BAD_SIGNATURE with no output;
- an instance with the handoff disabled reports NOT_CONFIGURED.

The evidence file lists the commits, the jar and image digests, the run IDs and the ledger and audit
rows. It contains no credentials. Image IDs change with each build; the Omega commit and Dockerfile
determine the content. The UI panel is not covered by the script: check it in the browser from the same
AuraTrade checkout.

## Operator: a bad file in the release outbox

The release adapter never overwrites a released file. A forged or conflicting file for a run therefore
blocks that run, and AuraTrade reports it as INVALID with no output. The run cannot succeed from that
file. To recover before the run's deadline:

1. Confirm the file is not the adapter's own output: check the signer key and the run's request digest
   against the release record in the deployment ticket.
2. Move the file out of the release outbox (do not edit it). Keep a copy for the incident record.
3. Expected, not yet tested: the adapter releases the genuine result on its next pass, if the raw result
   still exists and the deadline has not passed. Check the adapter's counters for `quarantined` falling
   to zero, and confirm the run reaches SUCCEEDED, before relying on this step.
4. If the deadline has passed, the run stays INVALID. Record it and submit a new run.

## Verification

- `./mvnw verify` runs the Omega unit and integration tests. The permission checks require a POSIX
  host; on Windows the configuration fails closed by design.
- Local end-to-end: `scripts/dev/omega-e2e.sh` (see above). Not yet run in Linux CI.
